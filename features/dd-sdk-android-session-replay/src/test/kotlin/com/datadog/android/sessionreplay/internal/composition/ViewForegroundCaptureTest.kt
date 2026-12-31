/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentityKind
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedMappingContext
import com.datadog.android.sessionreplay.utils.ALPHA_SHIFT_ANDROID
import com.datadog.android.utils.verifyLog
import com.google.android.material.internal.ForegroundLinearLayout
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.FloatForgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doNothing
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@ExtendWith(ForgeExtension::class)
internal class ViewForegroundCaptureTest {
    private val fakeFactory by lazy { DefaultCapturedIdentityFactory(RumViewIdentityScope("scope")) }
    private val fakePending = mutableListOf<PendingPixelCapture>()
    private val fakeContext by lazy {
        CapturedMappingContext(
            fakeFactory,
            fakeFactory.view(fakeFactory.window("window"), "view"),
            2f,
            bounds = CapturedBounds(10, 20, 50, 40),
            imagePrivacy = ImagePrivacy.MASK_NONE,
            textAndInputPrivacy = TextAndInputPrivacy.MASK_SENSITIVE_INPUTS,
            pendingPixelCaptureSink = PendingPixelCaptureSink(fakePending::add)
        )
    }
    private val mockInternalLogger: InternalLogger = mock()
    private val mockRasterizer: ViewForegroundRasterizer = mock()
    private val mockColorResolver: ForegroundColorResolver = mock()
    private val testedMapper by lazy { ViewForegroundCapture(mock(), mockRasterizer, mockColorResolver) }

    @Test
    fun `M capture a translucent foreground without a background W capture under MASK_ALL`() {
        // Given
        val stubDrawable: ColorDrawable = mock()
        val stubView = view(stubDrawable)
        whenever(mockColorResolver.resolve(stubDrawable)).thenReturn(0x80112233.toInt())

        // When
        val fakeForeground =
            checkNotNull(testedMapper.capture(stubView, fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_ALL)))

        // Then
        val fakeShape = fakeForeground.wireframe as CapturedWireframe.Shape
        assertThat(fakeShape.bounds).isEqualTo(fakeContext.bounds)
        assertThat(fakeShape.style?.backgroundColor).isEqualTo("#11223380")
        assertThat(fakeShape.style?.opacity).isNull()
        assertThat(fakeShape.identity).isNotEqualTo(fakeFactory.shapeWireframe(fakeContext.ownerIdentity))
        assertThat(fakeForeground.identity).isEqualTo(fakeFactory.layer(fakeContext.ownerIdentity, "foreground"))
        assertThat(fakePending).isEmpty()
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M omit fully transparent foregrounds W capture`() {
        // Given
        val stubDrawable: ColorDrawable = mock()
        whenever(mockColorResolver.resolve(stubDrawable)).thenReturn(0x00112233)

        // When
        val fakeForeground = testedMapper.capture(view(stubDrawable), fakeContext)

        // Then
        assertThat(fakeForeground).isNull()
        assertThat(fakePending).isEmpty()
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M keep the rounded outline and inset bounds W capture { solid foreground }`() {
        // Given
        val stubDrawable: ColorDrawable = mock()
        val stubView = view(stubDrawable)
        val mockProvider: ViewOutlineProvider = mock()
        val stubSdkVersion: BuildSdkVersionProvider = mock()
        whenever(stubSdkVersion.isAtLeastN).thenReturn(true)
        whenever(stubView.clipToOutline).thenReturn(true)
        whenever(stubView.outlineProvider).thenReturn(mockProvider)
        whenever(mockColorResolver.resolve(stubDrawable)).thenReturn(0x80112233.toInt())
        val testedCapture = ViewForegroundCapture(
            mockInternalLogger,
            mockRasterizer,
            mockColorResolver,
            buildSdkVersionProvider = stubSdkVersion
        )
        val fakeScaledContext = fakeContext.copy(viewScale = 2f, bounds = CapturedBounds(10, 20, 100, 80))
        mockConstruction(Outline::class.java) { outline, _ ->
            whenever(outline.canClip()).thenReturn(true)
            whenever(outline.getRect(any())).thenAnswer {
                val rect = it.getArgument<Rect>(0)
                rect.left = 10
                rect.top = 6
                rect.right = 90
                rect.bottom = 74
                true
            }
            whenever(outline.radius).thenReturn(12f)
        }.use {
            // When
            val result = testedCapture.capture(stubView, fakeScaledContext)

            // Then
            val shape = checkNotNull(result).wireframe as CapturedWireframe.Shape
            assertThat(shape.bounds).isEqualTo(CapturedBounds(20, 26, 80, 68))
            assertThat(shape.style?.cornerRadius).isEqualTo(12f)
            assertThat(shape.style?.backgroundColor).isEqualTo("#11223380")
            verifyNoInteractions(mockRasterizer)
        }
    }

    @Test
    fun `M apply the outline before scrolling and painting W rasterize`() {
        // Given
        val stubView = view()
        whenever(stubView.scrollX).thenReturn(8)
        val stubOutline: ViewOutlineClip = mock()
        val stubPath: Path = mock()
        whenever(stubOutline.toPath()).thenReturn(stubPath)
        val fakeBitmap = bitmap(isPainted = true)
        val testedRasterizer = DefaultViewForegroundRasterizer(mockInternalLogger)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888) }
                .thenReturn(fakeBitmap)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val result = testedRasterizer.rasterize(stubView, stubOutline)

                // Then
                assertThat(result).isSameAs(fakeBitmap)
                val mockCanvas = canvases.constructed().single()
                inOrder(mockCanvas, stubView) {
                    verify(mockCanvas).clipPath(stubPath)
                    verify(mockCanvas).translate(-8f, -0f)
                    verify(stubView).onDrawForeground(mockCanvas)
                }
            }
        }
    }

    @Test
    fun `M register complex foreground pixels as skipping text detection W capture {no text detector}`(
        forge: Forge
    ) {
        // Given
        val fakePrivacy = forge.anElementFrom(ImagePrivacy.MASK_LARGE_ONLY, ImagePrivacy.MASK_NONE)
        val stubView = view()
        val mockBitmap: Bitmap = mock()
        whenever(mockRasterizer.rasterize(stubView)).thenReturn(mockBitmap)

        // When
        val fakeForeground = checkNotNull(testedMapper.capture(stubView, fakeContext.copy(imagePrivacy = fakePrivacy)))

        // Then
        val fakePixel = fakeForeground.wireframe as CapturedWireframe.Pixel
        assertThat(fakePixel.bounds).isEqualTo(fakeContext.bounds)
        assertThat(fakePixel.resource).isEqualTo(PixelResource.Unresolved)
        assertThat(fakePending).containsExactly(
            PendingPixelCapture(
                fakePixel.identity,
                fakeForeground.identity,
                mockBitmap,
                skipsTextDetection = true,
                failure = PixelFailure.OMIT
            )
        )
        verifyNoInteractions(mockColorResolver)
    }

    @Test
    fun `M omit an arbitrary foreground W capture { text is masked and no detector is available }`() {
        // Given
        val stubView = view()
        val fakeMaskedContext = fakeContext.copy(textAndInputPrivacy = TextAndInputPrivacy.MASK_ALL)

        // When
        val result = testedMapper.capture(stubView, fakeMaskedContext)

        // Then
        assertThat(result).isNull()
        assertThat(fakePending).isEmpty()
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M omit custom foreground drawing W capture { large images are masked }`() {
        // Given
        val testedDetectingMapper = ViewForegroundCapture(
            mock(),
            mockRasterizer,
            mockColorResolver,
            pixelCapture = ViewPixelCapture(mock(), canMaskText = true)
        )
        val stubDrawable: ColorDrawable = mock()
        val stubView = stubbed(mock<ForegroundPaintingView>(), stubDrawable)
        val fakeMaskedContext = fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY)
        whenever(mockColorResolver.resolve(stubDrawable)).thenReturn(0x80112233.toInt())

        // When
        val result = testedDetectingMapper.capture(stubView, fakeMaskedContext)

        // Then
        val shape = checkNotNull(result).wireframe as CapturedWireframe.Shape
        assertThat(shape.style?.backgroundColor).isEqualTo("#11223380")
        assertThat(fakePending).isEmpty()
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M omit a custom foreground raster W capture { large images are masked }`() {
        // Given
        val testedDetectingMapper = ViewForegroundCapture(
            mock(),
            mockRasterizer,
            mockColorResolver,
            pixelCapture = ViewPixelCapture(mock(), canMaskText = true)
        )
        val stubView = stubbed(mock<ForegroundPaintingView>(), mock())
        val fakeMaskedContext = fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY)

        // When
        val result = testedDetectingMapper.capture(stubView, fakeMaskedContext)

        // Then
        assertThat(result).isNull()
        assertThat(fakePending).isEmpty()
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M register complex foreground pixels for text detection W capture {text detector}`(
        forge: Forge
    ) {
        // Given
        val fakePrivacy = forge.anElementFrom(ImagePrivacy.MASK_LARGE_ONLY, ImagePrivacy.MASK_NONE)
        val testedDetectingMapper = ViewForegroundCapture(
            mock(),
            mockRasterizer,
            mockColorResolver,
            pixelCapture = ViewPixelCapture(mock(), canMaskText = true)
        )
        val stubView = view()
        val mockBitmap: Bitmap = mock()
        whenever(mockRasterizer.rasterize(stubView)).thenReturn(mockBitmap)

        // When
        val fakeForeground =
            checkNotNull(testedDetectingMapper.capture(stubView, fakeContext.copy(imagePrivacy = fakePrivacy)))

        // Then
        val fakePixel = fakeForeground.wireframe as CapturedWireframe.Pixel
        assertThat(fakePixel.bounds).isEqualTo(fakeContext.bounds)
        assertThat(fakePixel.resource).isEqualTo(PixelResource.Unresolved)
        assertThat(fakePending).containsExactly(
            PendingPixelCapture(
                fakePixel.identity,
                fakeForeground.identity,
                mockBitmap,
                skipsTextDetection = false,
                failure = PixelFailure.OMIT
            )
        )
        verifyNoInteractions(mockColorResolver)
    }

    @Test
    fun `M omit the foreground W capture {view overrides onDrawForeground, no text detector}`() {
        // Given
        val stubView = stubbed(mock<ForegroundPaintingView>(), mock())

        // When
        val fakeForeground = testedMapper.capture(stubView, fakeContext)

        // Then
        assertThat(fakeForeground).isNull()
        assertThat(fakePending).isEmpty()
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M register the foreground pixels for text detection W capture {view overrides onDrawForeground}`() {
        // Given
        val testedDetectingMapper = ViewForegroundCapture(
            mock(),
            mockRasterizer,
            mockColorResolver,
            pixelCapture = ViewPixelCapture(mock(), canMaskText = true)
        )
        val stubView = stubbed(mock<ForegroundPaintingView>(), mock())
        val mockBitmap: Bitmap = mock()
        whenever(mockRasterizer.rasterize(stubView)).thenReturn(mockBitmap)

        // When
        val fakeForeground = checkNotNull(testedDetectingMapper.capture(stubView, fakeContext))

        // Then
        val fakePixel = fakeForeground.wireframe as CapturedWireframe.Pixel
        assertThat(fakePending).containsExactly(
            PendingPixelCapture(
                fakePixel.identity,
                fakeForeground.identity,
                mockBitmap,
                skipsTextDetection = false,
                failure = PixelFailure.OMIT
            )
        )
    }

    @Test
    fun `M keep the solid color W capture {view overrides onDrawForeground, no text detector}`() {
        // Given
        val stubDrawable: ColorDrawable = mock()
        val stubView = stubbed(mock<ForegroundPaintingView>(), stubDrawable)
        whenever(mockColorResolver.resolve(stubDrawable)).thenReturn(0x80112233.toInt())

        // When
        val fakeForeground = checkNotNull(testedMapper.capture(stubView, fakeContext))

        // Then
        val fakeShape = fakeForeground.wireframe as CapturedWireframe.Shape
        assertThat(fakeShape.style?.backgroundColor).isEqualTo("#11223380")
        assertThat(fakePending).isEmpty()
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M detect text in the foreground W capture {view overrides onDrawForeground, solid color}`() {
        // Given
        val testedDetectingMapper = ViewForegroundCapture(
            mock(),
            mockRasterizer,
            mockColorResolver,
            pixelCapture = ViewPixelCapture(mock(), canMaskText = true)
        )
        val stubView = stubbed(mock<ForegroundPaintingView>(), mock<ColorDrawable>())
        val mockBitmap: Bitmap = mock()
        whenever(mockRasterizer.rasterize(stubView)).thenReturn(mockBitmap)

        // When
        val fakeForeground = checkNotNull(testedDetectingMapper.capture(stubView, fakeContext))

        // Then
        val fakePixel = fakeForeground.wireframe as CapturedWireframe.Pixel
        assertThat(fakePending).containsExactly(
            PendingPixelCapture(
                fakePixel.identity,
                fakeForeground.identity,
                mockBitmap,
                skipsTextDetection = false,
                failure = PixelFailure.OMIT
            )
        )
        verifyNoInteractions(mockColorResolver)
    }

    @Test
    fun `M omit a large image foreground W capture under MASK_LARGE_ONLY`() {
        // Given
        val stubView = view(stubImage(intrinsicSizePx = 1000))

        // When
        val fakeForeground =
            testedMapper.capture(stubView, fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY))

        // Then
        assertThat(fakeForeground).isNull()
        assertThat(fakePending).isEmpty()
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M capture a small image foreground W capture under MASK_LARGE_ONLY`() {
        // Given
        val stubView = view(stubImage(intrinsicSizePx = 20))
        whenever(mockRasterizer.rasterize(stubView)).thenReturn(mock())

        // When
        val fakeForeground =
            testedMapper.capture(stubView, fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY))

        // Then
        assertThat(checkNotNull(fakeForeground).wireframe).isInstanceOf(CapturedWireframe.Pixel::class.java)
    }

    @Test
    fun `M capture a large image foreground W capture under MASK_NONE`() {
        // Given
        val stubView = view(stubImage(intrinsicSizePx = 1000))
        whenever(mockRasterizer.rasterize(stubView)).thenReturn(mock())

        // When
        val fakeForeground = testedMapper.capture(stubView, fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_NONE))

        // Then
        assertThat(checkNotNull(fakeForeground).wireframe).isInstanceOf(CapturedWireframe.Pixel::class.java)
    }

    @Test
    fun `M omit private foreground chrome without covering children W capture under MASK_ALL`() {
        // When
        val fakeForeground = testedMapper.capture(view(), fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_ALL))

        // Then
        assertThat(fakeForeground).isNull()
        assertThat(fakePending).isEmpty()
        verifyNoInteractions(mockRasterizer)
    }

    @ParameterizedTest
    @CsvSource("0, 80", "100, 0", "10000, 10000")
    fun `M avoid invalid or oversized raster captures W capture`(fakeWidth: Int, fakeHeight: Int) {
        // Given
        val stubView = view()
        whenever(stubView.width).thenReturn(fakeWidth)
        whenever(stubView.height).thenReturn(fakeHeight)

        // When
        val fakeForeground = testedMapper.capture(stubView, fakeContext)

        // Then
        assertThat(fakeForeground).isNull()
        assertThat(fakePending).isEmpty()
        verifyNoInteractions(mockRasterizer)
    }

    @ParameterizedTest
    @ValueSource(strings = ["gravity", "padding", "scroll"])
    fun `M use native placement for non filling solid foregrounds W capture`(fakeConstraint: String) {
        // Given
        val stubView = view(mock<ColorDrawable>())
        when (fakeConstraint) {
            "gravity" -> whenever(stubView.foregroundGravity).thenReturn(Gravity.BOTTOM or Gravity.END)
            "padding" -> whenever(stubView.paddingLeft).thenReturn(10)
            "scroll" -> whenever(stubView.scrollX).thenReturn(10)
        }
        whenever(mockRasterizer.rasterize(stubView)).thenReturn(mock())

        // When
        val fakeForeground = checkNotNull(testedMapper.capture(stubView, fakeContext))

        // Then
        assertThat(fakeForeground.wireframe).isInstanceOf(CapturedWireframe.Pixel::class.java)
        verifyNoInteractions(mockColorResolver)
    }

    @Test
    fun `M omit absent or failed foregrounds W capture`() {
        // Given
        val stubAbsent = view()
        whenever(stubAbsent.foreground).thenReturn(null)
        val stubFailed = view()

        // When
        assertThat(testedMapper.capture(stubAbsent, fakeContext)).isNull()
        assertThat(testedMapper.capture(stubFailed, fakeContext)).isNull()

        // Then
        assertThat(fakePending).isEmpty()
        verify(mockRasterizer, never()).rasterize(stubAbsent)
    }

    @Test
    fun `M draw only native foreground decorations W rasterize`() {
        // Given
        val stubDrawable: Drawable = mock()
        val stubView = view(stubDrawable)
        whenever(stubView.scrollX).thenReturn(10)
        whenever(stubView.scrollY).thenReturn(20)
        val mockBitmap = bitmap(isPainted = true)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
                val mockCanvas = canvases.constructed().last()
                inOrder(mockCanvas, stubView) {
                    verify(mockCanvas).translate(-10f, -20f)
                    verify(stubView).onDrawForeground(mockCanvas)
                }
                verify(stubView, never()).draw(any())
                verify(stubDrawable, never()).draw(any())
                verify(mockBitmap, never()).recycle()
            }
        }
    }

    @Test
    fun `M draw the foreground once W rasterize {getter forwards to View}`(
        @IntForgery(min = 1, max = 500) fakeWidth: Int,
        @IntForgery(min = 1, max = 500) fakeHeight: Int,
        @IntForgery(min = 1, max = 0xFF) fakeAlpha: Int,
        @IntForgery(min = 0, max = 0xFFFFFF) fakeRgb: Int
    ) {
        // Given
        val stubDrawable: Drawable = mock()
        val stubView = stubbed(mock<ForwardingForegroundView>(), stubDrawable, fakeWidth, fakeHeight)
        var painted = false
        whenever(stubView.onDrawForeground(any())).thenAnswer {
            stubDrawable.draw(it.getArgument(0))
            painted = true
            null
        }
        val mockBitmap = bitmap(
            isPainted = { painted },
            paintedPixel = (fakeAlpha shl ALPHA_SHIFT_ANDROID) or fakeRgb
        )
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
                verify(stubDrawable).draw(canvases.constructed().single())
            }
        }
    }

    @Test
    fun `M draw the kept foreground over its own bounds W rasterize {Material foreground}`(
        @IntForgery(min = 1, max = 500) fakeWidth: Int,
        @IntForgery(min = 1, max = 500) fakeHeight: Int,
        @IntForgery(min = 1, max = 0xFF) fakeAlpha: Int,
        @IntForgery(min = 0, max = 0xFFFFFF) fakeRgb: Int
    ) {
        // Given
        val stubDrawable: Drawable = mock()
        val stubView = stubbed(mock<ForegroundLinearLayout>(), stubDrawable, fakeWidth, fakeHeight)
        var painted = false
        whenever(stubDrawable.draw(any())).thenAnswer {
            painted = true
            null
        }
        val mockBitmap = bitmap(
            isPainted = { painted },
            paintedPixel = (fakeAlpha shl ALPHA_SHIFT_ANDROID) or fakeRgb
        )
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
                val mockCanvas = canvases.constructed().single()
                inOrder(stubView, stubDrawable) {
                    verify(stubView).onDrawForeground(mockCanvas)
                    verify(stubDrawable).draw(mockCanvas)
                }
                verify(stubDrawable, never()).setBounds(any(), any(), any(), any())
                verify(stubDrawable, never()).setBounds(any<Rect>())
                verify(stubView, never()).draw(any())
            }
        }
    }

    @Test
    fun `M draw the kept foreground over its own bounds W rasterize {custom View overrides getForeground}`(
        @IntForgery(min = 1, max = 500) fakeWidth: Int,
        @IntForgery(min = 1, max = 500) fakeHeight: Int,
        @IntForgery(min = 1, max = 0xFF) fakeAlpha: Int,
        @IntForgery(min = 0, max = 0xFFFFFF) fakeRgb: Int
    ) {
        // Given
        val stubDrawable: Drawable = mock()
        val stubView = stubbed(mock<CustomForegroundView>(), stubDrawable, fakeWidth, fakeHeight)
        var painted = false
        whenever(stubDrawable.draw(any())).thenAnswer {
            painted = true
            null
        }
        val mockBitmap = bitmap(
            isPainted = { painted },
            paintedPixel = (fakeAlpha shl ALPHA_SHIFT_ANDROID) or fakeRgb
        )
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
                val mockCanvas = canvases.constructed().single()
                inOrder(stubView, stubDrawable) {
                    verify(stubView).onDrawForeground(mockCanvas)
                    verify(stubDrawable).draw(mockCanvas)
                }
                verify(stubDrawable, never()).setBounds(any(), any(), any(), any())
                verify(stubDrawable, never()).setBounds(any<Rect>())
                verify(stubView, never()).draw(any())
            }
        }
    }

    @Test
    fun `M draw the kept ripple on the thumbnail and the full size bitmap W rasterize {Material foreground}`(
        @IntForgery(min = 65, max = 500) fakeWidth: Int,
        @IntForgery(min = 65, max = 500) fakeHeight: Int,
        @IntForgery(min = 1, max = 0xFF) fakeAlpha: Int,
        @IntForgery(min = 0, max = 0xFFFFFF) fakeRgb: Int
    ) {
        // Given
        val stubRipple = ripple()
        val stubView = stubbed(mock<ForegroundLinearLayout>(), stubRipple, fakeWidth, fakeHeight)
        val fakePixel = (fakeAlpha shl ALPHA_SHIFT_ANDROID) or fakeRgb
        val longSide = maxOf(fakeWidth, fakeHeight, 64)
        val fakeThumbWidth = maxOf(1, fakeWidth * 64 / longSide)
        val fakeThumbHeight = maxOf(1, fakeHeight * 64 / longSide)
        var drawCount = 0
        whenever(stubRipple.draw(any())).thenAnswer {
            drawCount++
            null
        }
        val mockThumbnail = bitmap(isPainted = { drawCount >= 1 }, paintedPixel = fakePixel)
        val mockBitmap = bitmap(isPainted = { drawCount >= 2 }, paintedPixel = fakePixel)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeThumbWidth, fakeThumbHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockThumbnail)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
                assertThat(canvases.constructed()).hasSize(2)
                val (mockThumbnailCanvas, mockCanvas) = canvases.constructed()
                verify(stubRipple).draw(mockThumbnailCanvas)
                verify(stubRipple).draw(mockCanvas)
            }
        }
    }

    @Test
    fun `M draw the kept ripple on thumbnail and bitmap W rasterize {custom View overrides getForeground}`(
        @IntForgery(min = 65, max = 500) fakeWidth: Int,
        @IntForgery(min = 65, max = 500) fakeHeight: Int,
        @IntForgery(min = 1, max = 0xFF) fakeAlpha: Int,
        @IntForgery(min = 0, max = 0xFFFFFF) fakeRgb: Int
    ) {
        // Given
        val stubRipple = ripple()
        val stubView = stubbed(mock<CustomForegroundView>(), stubRipple, fakeWidth, fakeHeight)
        val fakePixel = (fakeAlpha shl ALPHA_SHIFT_ANDROID) or fakeRgb
        val longSide = maxOf(fakeWidth, fakeHeight, 64)
        val fakeThumbWidth = maxOf(1, fakeWidth * 64 / longSide)
        val fakeThumbHeight = maxOf(1, fakeHeight * 64 / longSide)
        var drawCount = 0
        whenever(stubRipple.draw(any())).thenAnswer {
            drawCount++
            null
        }
        val mockThumbnail = bitmap(isPainted = { drawCount >= 1 }, paintedPixel = fakePixel)
        val mockBitmap = bitmap(isPainted = { drawCount >= 2 }, paintedPixel = fakePixel)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeThumbWidth, fakeThumbHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockThumbnail)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
                assertThat(canvases.constructed()).hasSize(2)
                val (mockThumbnailCanvas, mockCanvas) = canvases.constructed()
                verify(stubRipple).draw(mockThumbnailCanvas)
                verify(stubRipple).draw(mockCanvas)
            }
        }
    }

    @Test
    fun `M apply clipBounds before scrolling W rasterize {view has clipBounds}`(
        @IntForgery(min = 1, max = 500) fakeWidth: Int,
        @IntForgery(min = 1, max = 500) fakeHeight: Int,
        @IntForgery(min = 1, max = 100) fakeScrollX: Int,
        @IntForgery(min = 1, max = 100) fakeScrollY: Int,
        @IntForgery(min = 1, max = 0xFF) fakeAlpha: Int,
        @IntForgery(min = 0, max = 0xFFFFFF) fakeRgb: Int
    ) {
        // Given
        val stubView = view(widthPx = fakeWidth, heightPx = fakeHeight)
        val fakeClipBounds = Rect()
        val mockOutline: ViewOutlineClip = mock()
        val mockPath: Path = mock()
        whenever(mockOutline.toPath()).thenReturn(mockPath)
        whenever(stubView.clipBounds).thenReturn(fakeClipBounds)
        whenever(stubView.scrollX).thenReturn(fakeScrollX)
        whenever(stubView.scrollY).thenReturn(fakeScrollY)
        val mockBitmap = bitmap(
            isPainted = true,
            paintedPixel = (fakeAlpha shl ALPHA_SHIFT_ANDROID) or fakeRgb
        )
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView, mockOutline)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
                val mockCanvas = canvases.constructed().single()
                inOrder(mockCanvas, stubView) {
                    verify(mockCanvas).clipPath(mockPath)
                    verify(mockCanvas).clipRect(fakeClipBounds)
                    verify(mockCanvas).translate(-fakeScrollX.toFloat(), -fakeScrollY.toFloat())
                    verify(stubView).onDrawForeground(mockCanvas)
                }
            }
        }
    }

    @Test
    fun `M not clip the thumbnail to clipBounds W rasterize {ripple with clipBounds}`(
        @IntForgery(min = 65, max = 500) fakeWidth: Int,
        @IntForgery(min = 65, max = 500) fakeHeight: Int,
        @IntForgery(min = 1, max = 100) fakeScrollX: Int,
        @IntForgery(min = 1, max = 100) fakeScrollY: Int
    ) {
        // Given
        val stubRipple = ripple()
        val stubView = view(stubRipple, fakeWidth, fakeHeight)
        whenever(stubView.clipBounds).thenReturn(Rect())
        whenever(stubView.scrollX).thenReturn(fakeScrollX)
        whenever(stubView.scrollY).thenReturn(fakeScrollY)
        val longSide = maxOf(fakeWidth, fakeHeight, 64)
        val fakeThumbWidth = maxOf(1, fakeWidth * 64 / longSide)
        val fakeThumbHeight = maxOf(1, fakeHeight * 64 / longSide)
        val mockThumbnail = bitmap(isPainted = false)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeThumbWidth, fakeThumbHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockThumbnail)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isNull()
                val mockThumbnailCanvas = canvases.constructed().single()
                verify(mockThumbnailCanvas, never()).clipRect(any<Rect>())
                inOrder(mockThumbnailCanvas, stubView) {
                    verify(mockThumbnailCanvas).translate(-fakeScrollX.toFloat(), -fakeScrollY.toFloat())
                    verify(stubView).onDrawForeground(mockThumbnailCanvas)
                }
                verify(mockThumbnail).recycle()
            }
        }
    }

    @Test
    fun `M not fall back to foreground draw W rasterize {view overrides getForeground and onDrawForeground}`(
        @IntForgery(min = 1, max = 500) fakeWidth: Int,
        @IntForgery(min = 1, max = 500) fakeHeight: Int
    ) {
        // Given
        val stubDrawable: Drawable = mock()
        val stubView = stubbed(mock<SuppressingForegroundView>(), stubDrawable, fakeWidth, fakeHeight)
        val mockBitmap = bitmap(isPainted = false)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isNull()
                verify(stubView).onDrawForeground(canvases.constructed().single())
                verify(stubDrawable, never()).draw(any())
                verify(mockBitmap).recycle()
            }
        }
    }

    @Test
    fun `M draw the kept foreground W rasterize {Material foreground subclass overrides onDrawForeground}`(
        @IntForgery(min = 1, max = 500) fakeWidth: Int,
        @IntForgery(min = 1, max = 500) fakeHeight: Int,
        @IntForgery(min = 1, max = 0xFF) fakeAlpha: Int,
        @IntForgery(min = 0, max = 0xFFFFFF) fakeRgb: Int
    ) {
        // Given
        val stubDrawable: Drawable = mock()
        val stubView = stubbed(
            mock<ForegroundLinearLayoutWithCustomOnDrawForeground>(),
            stubDrawable,
            fakeWidth,
            fakeHeight
        )
        var painted = false
        whenever(stubDrawable.draw(any())).thenAnswer {
            painted = true
            null
        }
        val mockBitmap = bitmap(
            isPainted = { painted },
            paintedPixel = (fakeAlpha shl ALPHA_SHIFT_ANDROID) or fakeRgb
        )
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
                val mockCanvas = canvases.constructed().single()
                inOrder(stubView, stubDrawable) {
                    verify(stubView).onDrawForeground(mockCanvas)
                    verify(stubDrawable).draw(mockCanvas)
                }
                verify(stubDrawable, never()).setBounds(any(), any(), any(), any())
                verify(stubDrawable, never()).setBounds(any<Rect>())
                verify(stubView, never()).draw(any())
            }
        }
    }

    @Test
    fun `M log the failure and recycle the bitmap W rasterize {kept foreground fails to draw}`() {
        // Given
        val stubDrawable: Drawable = mock()
        val fakeError = IllegalStateException("draw")
        whenever(stubDrawable.draw(any())).thenThrow(fakeError)
        val stubView = stubbed(mock<ForegroundLinearLayout>(), stubDrawable)
        val mockBitmap: Bitmap = mock()
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use {
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mockInternalLogger).rasterize(stubView)

                // Then
                assertThat(fakeResult).isNull()
                mockInternalLogger.verifyLog(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.MAINTAINER,
                    "Failed to rasterize view foreground",
                    throwable = fakeError,
                    onlyOnce = true
                )
                verify(mockBitmap).recycle()
            }
        }
    }

    @Test
    fun `M draw within the raster budget W rasterize {foreground is over budget}`() {
        // Given
        val stubView = view()
        whenever(stubView.width).thenReturn(4000)
        whenever(stubView.height).thenReturn(3000)
        val mockBitmap = bitmap(isPainted = true)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(1869, 1402, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mockInternalLogger).rasterize(stubView)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
                verify(canvases.constructed().last()).scale(1869 / 4000f, 1402 / 3000f)
            }
        }
    }

    @Test
    fun `M judge a non-ripple foreground on its own raster W rasterize {thumbnail would find it empty}`() {
        // Given
        val stubView = view()
        val mockBitmap = bitmap(isPainted = true)
        val mockThumbnail = bitmap(isPainted = false)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(64, 51, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockThumbnail)
            mockConstruction(Canvas::class.java).use {
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
                bitmapFactory.verify({ Bitmap.createBitmap(64, 51, Bitmap.Config.ARGB_8888) }, never())
            }
        }
    }

    @Test
    fun `M return nothing and release the raster W rasterize {non-ripple foreground paints nothing}`() {
        // Given
        val stubView = view()
        val mockBitmap = bitmap(isPainted = false)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use {
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isNull()
                verify(mockBitmap).recycle()
            }
        }
    }

    @Test
    fun `M keep the raster W rasterize {only the last rows of a non-ripple foreground paint}`() {
        // Given
        val stubView = view()
        val mockBitmap = bitmap(isPainted = true, paintedRow = 79)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use {
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
                verify(mockBitmap, never()).recycle()
            }
        }
    }

    @Test
    fun `M return nothing without a full size bitmap W rasterize {ripple paints nothing}`() {
        // Given
        val stubView = view(ripple())
        val mockThumbnail = bitmap(isPainted = false)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(64, 51, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockThumbnail)
            mockConstruction(Canvas::class.java).use {
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isNull()
                bitmapFactory.verify({ Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888) }, never())
                verify(mockThumbnail).recycle()
            }
        }
    }

    @Test
    fun `M retain custom foreground painting W rasterize {color is transparent}`() {
        // Given
        val stubView = stubbed(mock<ForegroundPaintingView>(), color(PixelFormat.TRANSPARENT))
        val mockBitmap = bitmap(isPainted = true)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
                verify(stubView).onDrawForeground(canvases.constructed().single())
            }
        }
    }

    @Test
    fun `M return nothing without drawing W rasterize {foreground is a fully transparent color}`(
        @IntForgery(min = 1, max = 500) fakeWidth: Int,
        @IntForgery(min = 1, max = 500) fakeHeight: Int
    ) {
        // Given
        val stubView = view(color(PixelFormat.TRANSPARENT), fakeWidth, fakeHeight)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            mockConstruction(Canvas::class.java).use {
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isNull()
                bitmapFactory.verifyNoInteractions()
                verify(stubView, never()).onDrawForeground(any())
            }
        }
    }

    @Test
    fun `M draw the full size bitmap W rasterize {state list is in a fully transparent state}`(
        @IntForgery(min = 1, max = 500) fakeWidth: Int,
        @IntForgery(min = 1, max = 500) fakeHeight: Int,
        @IntForgery(min = 1, max = 0xFF) fakeAlpha: Int,
        @IntForgery(min = 0, max = 0xFFFFFF) fakeRgb: Int
    ) {
        // Given
        val stubList: StateListDrawable = mock()
        val stubColor = color(PixelFormat.TRANSPARENT)
        whenever(stubList.current).thenReturn(stubColor)
        val stubView = view(stubList, fakeWidth, fakeHeight)
        val mockBitmap = bitmap(
            isPainted = true,
            paintedPixel = (fakeAlpha shl ALPHA_SHIFT_ANDROID) or fakeRgb
        )
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
                verify(stubView).onDrawForeground(canvases.constructed().single())
            }
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun `M draw the full size bitmap W rasterize {ColorDrawable subclass claims to be transparent}`(
        @IntForgery(min = 1, max = 500) fakeWidth: Int,
        @IntForgery(min = 1, max = 500) fakeHeight: Int,
        @IntForgery(min = 1, max = 0xFF) fakeAlpha: Int,
        @IntForgery(min = 0, max = 0xFFFFFF) fakeRgb: Int
    ) {
        // Given
        val stubColorSubclass: PaintingColorDrawable = mock()
        whenever(stubColorSubclass.current).thenReturn(stubColorSubclass)
        whenever(stubColorSubclass.opacity).thenReturn(PixelFormat.TRANSPARENT)
        val stubView = view(stubColorSubclass, fakeWidth, fakeHeight)
        val mockBitmap = bitmap(
            isPainted = true,
            paintedPixel = (fakeAlpha shl ALPHA_SHIFT_ANDROID) or fakeRgb
        )
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
                verify(stubView).onDrawForeground(canvases.constructed().single())
            }
        }
    }

    @Test
    fun `M draw the full size bitmap W rasterize {color is translucent}`() {
        // Given
        val stubView = view(color(PixelFormat.TRANSLUCENT))
        val mockBitmap = bitmap(isPainted = true)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use {
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
            }
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun `M draw the full size bitmap W rasterize {custom drawable claims to be transparent}`() {
        // Given
        val stubCustom: Drawable = mock()
        whenever(stubCustom.current).thenReturn(stubCustom)
        whenever(stubCustom.opacity).thenReturn(PixelFormat.TRANSPARENT)
        val stubView = view(stubCustom)
        val mockBitmap = bitmap(isPainted = true)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use {
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
            }
        }
    }

    @Test
    fun `M return nothing without a full size bitmap W rasterize {state list ripple paints nothing}`() {
        // Given
        val stubRipple = ripple()
        val stubStateList: StateListDrawable = mock()
        whenever(stubStateList.current).thenReturn(stubRipple)
        val stubView = view(stubStateList)
        val mockThumbnail = bitmap(isPainted = false)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(64, 51, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockThumbnail)
            mockConstruction(Canvas::class.java).use {
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isNull()
                bitmapFactory.verify({ Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888) }, never())
                verify(mockThumbnail).recycle()
            }
        }
    }

    @Test
    fun `M return nothing without a full size bitmap W rasterize {ripple has only a mask}`() {
        // Given
        val stubView = view(ripple(hasMask = true))
        val mockThumbnail = bitmap(isPainted = false)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(64, 51, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockThumbnail)
            mockConstruction(Canvas::class.java).use {
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isNull()
                bitmapFactory.verify({ Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888) }, never())
                verify(mockThumbnail).recycle()
            }
        }
    }

    @Test
    fun `M draw the full size bitmap without a thumbnail W rasterize {ripple has a content layer}`(
        @BoolForgery fakeHasMask: Boolean
    ) {
        // Given
        val stubView = view(ripple(contentLayers = 1, hasMask = fakeHasMask))
        val mockBitmap = bitmap(isPainted = true)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use {
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
                bitmapFactory.verify({ Bitmap.createBitmap(64, 51, Bitmap.Config.ARGB_8888) }, never())
            }
        }
    }

    @Test
    fun `M draw the full size bitmap W rasterize {ripple paints}`() {
        // Given
        val stubView = view(ripple())
        val mockBitmap = bitmap(isPainted = true)
        val mockThumbnail = bitmap(isPainted = true)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(64, 51, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockThumbnail)
            mockConstruction(Canvas::class.java).use {
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isSameAs(mockBitmap)
                verify(mockThumbnail).recycle()
            }
        }
    }

    @Test
    fun `M recycle both bitmaps W rasterize {full size drawing fails}`() {
        // Given
        val stubView = view(ripple())
        doNothing().doThrow(IllegalStateException("draw")).whenever(stubView).onDrawForeground(any())
        val mockBitmap: Bitmap = mock()
        val mockThumbnail = bitmap(isPainted = true)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(64, 51, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockThumbnail)
            mockConstruction(Canvas::class.java).use {
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isNull()
                verify(mockBitmap).recycle()
                verify(mockThumbnail).recycle()
            }
        }
    }

    @Test
    fun `M release the thumbnail W rasterize {thumbnail drawing fails}`() {
        // Given
        val stubView = view(ripple())
        whenever(stubView.onDrawForeground(any())).thenThrow(IllegalStateException("draw"))
        val mockThumbnail = bitmap(isPainted = true)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(64, 51, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockThumbnail)
            mockConstruction(Canvas::class.java).use {
                // When
                val fakeResult = DefaultViewForegroundRasterizer(mock()).rasterize(stubView)

                // Then
                assertThat(fakeResult).isNull()
                bitmapFactory.verify({ Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888) }, never())
                verify(mockThumbnail).recycle()
            }
        }
    }

    @Test
    fun `M log the failure once W rasterize {drawing fails}`() {
        // Given
        val stubView = view()
        val fakeError = IllegalStateException("draw")
        whenever(stubView.onDrawForeground(any())).thenThrow(fakeError)
        val mockBitmap: Bitmap = mock()
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use {
                // When
                DefaultViewForegroundRasterizer(mockInternalLogger).rasterize(stubView)

                // Then
                mockInternalLogger.verifyLog(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.MAINTAINER,
                    "Failed to rasterize view foreground",
                    throwable = fakeError,
                    onlyOnce = true
                )
                verify(mockBitmap).recycle()
            }
        }
    }

    @Test
    fun `M log the failure once W resolve {drawing fails}`() {
        // Given
        val stubDrawable: ColorDrawable = mock()
        whenever(stubDrawable.bounds).thenReturn(Rect())
        val fakeError = IllegalStateException("draw")
        val mockSample = sampleOf(stubDrawable)
        whenever(mockSample.draw(any())).thenThrow(fakeError)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }.thenReturn(mock())
            mockConstruction(Canvas::class.java).use {
                // When
                DefaultForegroundColorResolver(mockInternalLogger).resolve(stubDrawable)

                // Then
                mockInternalLogger.verifyLog(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.MAINTAINER,
                    "Failed to resolve foreground color",
                    throwable = fakeError,
                    onlyOnce = true
                )
            }
        }
    }

    @Test
    fun `M sample a copy and leave the live drawable untouched W resolve {drawable has no bounds yet}`() {
        // Given
        val stubDrawable: ColorDrawable = mock()
        whenever(stubDrawable.bounds).thenReturn(Rect())
        val fakeState = intArrayOf(1, 2)
        val mockFilter: ColorFilter = mock()
        whenever(stubDrawable.state).thenReturn(fakeState)
        whenever(stubDrawable.colorFilter).thenReturn(mockFilter)
        val mockSample = sampleOf(stubDrawable)
        val mockBitmap: Bitmap = mock()
        whenever(mockBitmap.getPixel(0, 0)).thenReturn(0x80112233.toInt())
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use {
                // When
                val fakeResult = DefaultForegroundColorResolver(mock()).resolve(stubDrawable)

                // Then
                assertThat(fakeResult).isEqualTo(0x80112233.toInt())
                inOrder(mockSample) {
                    verify(mockSample).setState(fakeState)
                    verify(mockSample).setColorFilter(mockFilter)
                    verify(mockSample).setBounds(0, 0, 1, 1)
                    verify(mockSample).draw(any())
                }
                verify(stubDrawable, never()).setBounds(any(), any(), any(), any())
                verify(stubDrawable, never()).setBounds(any<Rect>())
                verify(stubDrawable, never()).draw(any())
                verify(mockBitmap).recycle()
            }
        }
    }

    @Test
    fun `M draw the live drawable over its bounds W resolve`() {
        // Given
        val stubDrawable: ColorDrawable = mock()
        whenever(stubDrawable.bounds).thenReturn(Rect(10, 20, 110, 70))
        val mockBitmap: Bitmap = mock()
        whenever(mockBitmap.getPixel(0, 0)).thenReturn(0x8000ff00.toInt())
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use { fakeCanvases ->
                // When
                val fakeResult = DefaultForegroundColorResolver(mock()).resolve(stubDrawable)

                // Then
                assertThat(fakeResult).isEqualTo(0x8000ff00.toInt())
                val mockCanvas = fakeCanvases.constructed().single()
                inOrder(mockCanvas, stubDrawable) {
                    verify(mockCanvas).scale(0.01f, 0.02f)
                    verify(mockCanvas).translate(-10f, -20f)
                    verify(stubDrawable).draw(mockCanvas)
                }
                verify(stubDrawable, never()).setBounds(any(), any(), any(), any())
                verify(stubDrawable, never()).setBounds(any<Rect>())
                verify(stubDrawable, never()).setState(any())
                verify(stubDrawable, never()).setColorFilter(any<ColorFilter>())
                verify(mockBitmap).recycle()
            }
        }
    }

    @Test
    fun `M release the color sample W resolve {drawing the live drawable fails}`() {
        // Given
        val stubDrawable: ColorDrawable = mock()
        whenever(stubDrawable.bounds).thenReturn(Rect(0, 0, 100, 50))
        whenever(stubDrawable.draw(any())).thenThrow(IllegalStateException("draw"))
        val mockBitmap: Bitmap = mock()
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use {
                // When
                val fakeResult = DefaultForegroundColorResolver(mock()).resolve(stubDrawable)

                // Then
                assertThat(fakeResult).isNull()
                verify(mockBitmap).recycle()
            }
        }
    }

    @Test
    fun `M release the color sample W resolve {drawing the copy fails}`() {
        // Given
        val stubDrawable: ColorDrawable = mock()
        whenever(stubDrawable.bounds).thenReturn(Rect())
        val mockSample = sampleOf(stubDrawable)
        whenever(mockSample.draw(any())).thenThrow(IllegalStateException("draw"))
        val mockBitmap: Bitmap = mock()
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use {
                // When
                val fakeResult = DefaultForegroundColorResolver(mock()).resolve(stubDrawable)

                // Then
                assertThat(fakeResult).isNull()
                verify(mockBitmap).recycle()
                verify(stubDrawable, never()).setBounds(any(), any(), any(), any())
                verify(stubDrawable, never()).draw(any())
            }
        }
    }

    @Test
    fun `M return null W resolve {drawable has no bounds and no constant state}`() {
        // Given
        val stubDrawable: ColorDrawable = mock()
        whenever(stubDrawable.bounds).thenReturn(Rect())

        // When
        val fakeResult = DefaultForegroundColorResolver(mock()).resolve(stubDrawable)

        // Then
        assertThat(fakeResult).isNull()
        verify(stubDrawable, never()).draw(any())
    }

    private fun bitmap(
        isPainted: Boolean,
        paintedRow: Int = 0,
        paintedPixel: Int = 0x80112233.toInt()
    ): Bitmap = bitmap({ isPainted }, paintedRow, paintedPixel)

    private fun bitmap(
        isPainted: () -> Boolean,
        paintedRow: Int = 0,
        paintedPixel: Int = 0x80112233.toInt()
    ): Bitmap {
        val mockBitmap: Bitmap = mock()
        whenever(mockBitmap.getPixels(any(), any(), any(), any(), any(), any(), any())).thenAnswer {
            val fakeTop = it.getArgument<Int>(4)
            val fakeRows = it.getArgument<Int>(6)
            if (isPainted() && paintedRow in fakeTop until fakeTop + fakeRows) {
                it.getArgument<IntArray>(0)[(paintedRow - fakeTop) * it.getArgument<Int>(2)] = paintedPixel
            }
            null
        }
        return mockBitmap
    }

    @Suppress("DEPRECATION")
    private fun color(opacity: Int): ColorDrawable {
        val stubColor: ColorDrawable = mock()
        whenever(stubColor.current).thenReturn(stubColor)
        whenever(stubColor.opacity).thenReturn(opacity)
        return stubColor
    }

    private fun ripple(contentLayers: Int = 0, hasMask: Boolean = false): RippleDrawable {
        val stubRipple: RippleDrawable = mock()
        whenever(stubRipple.current).thenReturn(stubRipple)
        whenever(stubRipple.numberOfLayers).thenReturn(contentLayers + if (hasMask) 1 else 0)
        if (hasMask) {
            whenever(stubRipple.findDrawableByLayerId(android.R.id.mask)).thenReturn(mock())
        }
        return stubRipple
    }

    private fun view(drawable: Drawable = mock(), widthPx: Int = 100, heightPx: Int = 80): View =
        stubbed(mock(), drawable, widthPx, heightPx)

    private fun <T : View> stubbed(stubView: T, drawable: Drawable, widthPx: Int = 100, heightPx: Int = 80): T {
        whenever(stubView.width).thenReturn(widthPx)
        whenever(stubView.height).thenReturn(heightPx)
        whenever(stubView.foreground).thenReturn(drawable)
        whenever(stubView.foregroundGravity).thenReturn(Gravity.FILL)
        val stubResources: Resources = mock()
        whenever(stubResources.displayMetrics).thenReturn(
            DisplayMetrics().apply {
                widthPixels = 1000
                heightPixels = 1000
            }
        )
        whenever(stubView.resources).thenReturn(stubResources)
        return stubView
    }

    private fun stubImage(intrinsicSizePx: Int): Drawable {
        val stubImage: Drawable = mock()
        whenever(stubImage.intrinsicWidth).thenReturn(intrinsicSizePx)
        whenever(stubImage.intrinsicHeight).thenReturn(intrinsicSizePx)
        return stubImage
    }

    private fun sampleOf(stubDrawable: ColorDrawable): Drawable {
        val mockSample: Drawable = mock()
        whenever(mockSample.mutate()).thenReturn(mockSample)
        val stubConstantState: Drawable.ConstantState = mock()
        whenever(stubConstantState.newDrawable()).thenReturn(mockSample)
        whenever(stubDrawable.constantState).thenReturn(stubConstantState)
        return mockSample
    }
}

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class ViewForegroundOutlineCaptureTest {
    @Mock lateinit var mockInternalLogger: InternalLogger

    @Mock lateinit var mockRasterizer: ViewForegroundRasterizer

    @Mock lateinit var mockColorResolver: ForegroundColorResolver

    @Mock lateinit var mockPixelCapture: ViewPixelCapture

    @Mock lateinit var mockIdentityFactory: CapturedIdentityFactory

    @Mock lateinit var mockProvider: ViewOutlineProvider

    @Mock lateinit var stubSdkVersion: BuildSdkVersionProvider

    @Mock lateinit var stubView: View

    @Mock lateinit var stubDrawable: Drawable

    private val fakeIdentity = CapturedIdentity(
        RumViewIdentityScope("scope"),
        CapturedIdentityKind.VIEW,
        null,
        emptyList(),
        "view",
        1L
    )
    private var fakeWidth = 0
    private var fakeHeight = 0
    private lateinit var fakeContext: CapturedMappingContext
    private lateinit var testedCapture: ViewForegroundCapture

    @BeforeEach
    fun setUp(forge: Forge) {
        fakeWidth = forge.anInt(min = 1, max = 500)
        fakeHeight = forge.anInt(min = 1, max = 500)
        val fakeScreenDensity = forge.aFloat(min = 0.75f, max = 4f)
        whenever(stubView.foreground).thenReturn(stubDrawable)
        whenever(stubView.width).thenReturn(fakeWidth)
        whenever(stubView.height).thenReturn(fakeHeight)
        whenever(stubView.clipToOutline).thenReturn(true)
        whenever(stubView.outlineProvider).thenReturn(mockProvider)
        whenever(mockIdentityFactory.layer(any(), any())).thenReturn(fakeIdentity)
        fakeContext = CapturedMappingContext(
            mockIdentityFactory,
            fakeIdentity,
            fakeScreenDensity,
            bounds = CapturedBounds(0, 0, fakeWidth.toLong(), fakeHeight.toLong())
        )
        testedCapture = ViewForegroundCapture(
            mockInternalLogger,
            mockRasterizer,
            mockColorResolver,
            pixelCapture = mockPixelCapture,
            buildSdkVersionProvider = stubSdkVersion
        )
    }

    @Test
    fun `M omit a masked foreground W capture { outline is unreadable on API 23 }`() {
        // Given
        whenever(stubSdkVersion.isAtLeastN).thenReturn(false)
        mockConstruction(Outline::class.java) { outline, _ ->
            whenever(outline.isEmpty).thenReturn(false)
            whenever(outline.canClip()).thenReturn(true)
        }.use { outlines ->
            // When
            val result = testedCapture.capture(stubView, fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_ALL))

            // Then
            assertThat(result).isNull()
            val mockOutline = outlines.constructed().single()
            verify(mockProvider).getOutline(stubView, mockOutline)
            verify(mockOutline, never()).getRect(any())
            verify(mockOutline, never()).radius
            verifyNoInteractions(mockPixelCapture, mockRasterizer)
        }
    }

    @Test
    fun `M capture unclipped W capture { ignored outline on API 23 }`(
        @BoolForgery fakeEmpty: Boolean
    ) {
        // Given
        val mockWireframe: CapturedWireframe = mock()
        whenever(stubSdkVersion.isAtLeastN).thenReturn(false)
        whenever(mockPixelCapture.captureDecoration(any(), any(), any(), any(), any())).thenAnswer {
            it.getArgument<() -> Bitmap?>(4).invoke()
            mockWireframe
        }
        mockConstruction(Outline::class.java) { outline, _ ->
            whenever(outline.isEmpty).thenReturn(fakeEmpty)
            whenever(outline.canClip()).thenReturn(fakeEmpty)
        }.use { outlines ->
            // When
            val result = testedCapture.capture(stubView, fakeContext)

            // Then
            assertThat(checkNotNull(result).wireframe).isSameAs(mockWireframe)
            val mockOutline = outlines.constructed().single()
            verify(mockProvider).getOutline(stubView, mockOutline)
            verify(mockOutline, never()).getRect(any())
            verify(mockOutline, never()).radius
            verify(mockRasterizer).rasterize(stubView)
            verify(mockRasterizer, never()).rasterize(any(), any())
        }
    }

    @Test
    fun `M capture unclipped W capture { software rendered attached view }`() {
        // Given
        val mockWireframe: CapturedWireframe = mock()
        whenever(stubView.isAttachedToWindow).thenReturn(true)
        whenever(stubView.isHardwareAccelerated).thenReturn(false)
        whenever(stubSdkVersion.isAtLeastN).thenReturn(true)
        whenever(mockPixelCapture.captureDecoration(any(), any(), any(), any(), any())).thenAnswer {
            it.getArgument<() -> Bitmap?>(4).invoke()
            mockWireframe
        }

        // When
        val result = testedCapture.capture(stubView, fakeContext)

        // Then
        assertThat(checkNotNull(result).wireframe).isSameAs(mockWireframe)
        verifyNoInteractions(mockProvider)
        verify(mockRasterizer).rasterize(stubView)
        verify(mockRasterizer, never()).rasterize(any(), any())
    }

    @Test
    fun `M capture unclipped W capture { software layer ancestor }`(
        @BoolForgery fakeDirectParent: Boolean
    ) {
        // Given
        val mockWireframe: CapturedWireframe = mock()
        val mockSoftwareAncestor: ViewGroup = mock()
        whenever(mockSoftwareAncestor.layerType).thenReturn(View.LAYER_TYPE_SOFTWARE)
        if (fakeDirectParent) {
            whenever(stubView.parent).thenReturn(mockSoftwareAncestor)
        } else {
            val mockIntermediateParent: ViewGroup = mock()
            whenever(mockIntermediateParent.layerType).thenReturn(View.LAYER_TYPE_NONE)
            whenever(mockIntermediateParent.parent).thenReturn(mockSoftwareAncestor)
            whenever(stubView.parent).thenReturn(mockIntermediateParent)
        }
        whenever(stubSdkVersion.isAtLeastN).thenReturn(true)
        whenever(mockPixelCapture.captureDecoration(any(), any(), any(), any(), any())).thenAnswer {
            it.getArgument<() -> Bitmap?>(4).invoke()
            mockWireframe
        }

        // When
        val result = testedCapture.capture(stubView, fakeContext)

        // Then
        assertThat(checkNotNull(result).wireframe).isSameAs(mockWireframe)
        verifyNoInteractions(mockProvider)
        verify(mockRasterizer).rasterize(stubView)
        verify(mockRasterizer, never()).rasterize(any(), any())
    }

    @Test
    fun `M capture clipped W capture { own software layer without software ancestor }`(
        @FloatForgery(min = 1f, max = 50f) fakeRadius: Float
    ) {
        // Given
        val mockWireframe: CapturedWireframe = mock()
        val mockParent: ViewGroup = mock()
        whenever(mockParent.layerType).thenReturn(View.LAYER_TYPE_NONE)
        whenever(stubView.layerType).thenReturn(View.LAYER_TYPE_SOFTWARE)
        whenever(stubView.parent).thenReturn(mockParent)
        whenever(stubSdkVersion.isAtLeastN).thenReturn(true)
        whenever(mockPixelCapture.captureDecoration(any(), any(), any(), any(), any())).thenAnswer {
            it.getArgument<() -> Bitmap?>(4).invoke()
            mockWireframe
        }
        mockConstruction(Outline::class.java) { outline, _ ->
            whenever(outline.canClip()).thenReturn(true)
            whenever(outline.getRect(any())).thenAnswer {
                val rect = it.getArgument<Rect>(0)
                rect.left = 0
                rect.top = 0
                rect.right = fakeWidth
                rect.bottom = fakeHeight
                true
            }
            whenever(outline.radius).thenReturn(fakeRadius)
        }.use { outlines ->
            // When
            val result = testedCapture.capture(stubView, fakeContext)

            // Then
            assertThat(checkNotNull(result).wireframe).isSameAs(mockWireframe)
            verify(mockProvider).getOutline(stubView, outlines.constructed().single())
            verify(mockRasterizer).rasterize(eq(stubView), any())
            verify(mockRasterizer, never()).rasterize(stubView)
        }
    }

    @Test
    fun `M omit an uncapturable foreground W capture { outline has no readable rectangle }`() {
        // Given
        whenever(stubSdkVersion.isAtLeastN).thenReturn(true)
        mockConstruction(Outline::class.java) { outline, _ ->
            whenever(outline.canClip()).thenReturn(true)
        }.use { outlines ->
            // When
            val result = testedCapture.capture(stubView, fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_NONE))

            // Then
            assertThat(result).isNull()
            verify(mockProvider).getOutline(stubView, outlines.constructed().single())
            verifyNoInteractions(mockPixelCapture, mockRasterizer)
        }
    }

    @Test
    fun `M capture unclipped W capture { outline is empty }`() {
        // Given
        val mockWireframe: CapturedWireframe = mock()
        whenever(stubSdkVersion.isAtLeastN).thenReturn(true)
        whenever(mockPixelCapture.captureDecoration(any(), any(), any(), any(), any())).thenAnswer {
            it.getArgument<() -> Bitmap?>(4).invoke()
            mockWireframe
        }
        mockConstruction(Outline::class.java) { outline, _ ->
            whenever(outline.isEmpty).thenReturn(true)
            whenever(outline.canClip()).thenReturn(true)
        }.use { outlines ->
            // When
            val result = testedCapture.capture(stubView, fakeContext)

            // Then
            assertThat(checkNotNull(result).wireframe).isSameAs(mockWireframe)
            verify(mockProvider).getOutline(stubView, outlines.constructed().single())
            verify(mockRasterizer).rasterize(stubView)
            verify(mockRasterizer, never()).rasterize(any(), any())
        }
    }

    @Test
    fun `M capture unclipped W capture { outline cannot clip }`() {
        // Given
        val mockWireframe: CapturedWireframe = mock()
        whenever(stubSdkVersion.isAtLeastN).thenReturn(true)
        whenever(mockPixelCapture.captureDecoration(any(), any(), any(), any(), any())).thenAnswer {
            it.getArgument<() -> Bitmap?>(4).invoke()
            mockWireframe
        }
        mockConstruction(Outline::class.java) { outline, _ ->
            whenever(outline.isEmpty).thenReturn(false)
            whenever(outline.canClip()).thenReturn(false)
        }.use { outlines ->
            // When
            val result = testedCapture.capture(stubView, fakeContext)

            // Then
            assertThat(checkNotNull(result).wireframe).isSameAs(mockWireframe)
            verify(mockProvider).getOutline(stubView, outlines.constructed().single())
            verify(mockRasterizer).rasterize(stubView)
            verify(mockRasterizer, never()).rasterize(any(), any())
        }
    }

    @Test
    fun `M omit a solid foreground W capture { outline extends past view bounds }`(
        @IntForgery(min = 1, max = 0xFF) fakeAlpha: Int,
        @IntForgery(min = 0, max = 0xFFFFFF) fakeRgb: Int,
        @IntForgery(min = 1, max = 50) fakeOverflow: Int,
        @FloatForgery(min = 1f, max = 50f) fakeRadius: Float
    ) {
        // Given
        val stubColorDrawable: ColorDrawable = mock()
        val fakeColor = (fakeAlpha shl ALPHA_SHIFT_ANDROID) or fakeRgb
        whenever(stubView.foreground).thenReturn(stubColorDrawable)
        whenever(stubView.foregroundGravity).thenReturn(Gravity.FILL)
        whenever(stubSdkVersion.isAtLeastN).thenReturn(true)
        whenever(mockColorResolver.resolve(stubColorDrawable)).thenReturn(fakeColor)
        mockConstruction(Outline::class.java) { outline, _ ->
            whenever(outline.canClip()).thenReturn(true)
            whenever(outline.getRect(any())).thenAnswer {
                val rect = it.getArgument<Rect>(0)
                rect.left = 0
                rect.top = 0
                rect.right = fakeWidth
                rect.bottom = fakeHeight + fakeOverflow
                true
            }
            whenever(outline.radius).thenReturn(fakeRadius)
        }.use { outlines ->
            // When
            val result = testedCapture.capture(stubView, fakeContext)

            // Then
            assertThat(result).isNull()
            verify(mockColorResolver).resolve(stubColorDrawable)
            verify(mockProvider).getOutline(stubView, outlines.constructed().single())
            verify(mockIdentityFactory, never()).placeholderWireframe(any())
            verifyNoInteractions(mockPixelCapture, mockRasterizer)
        }
    }

    @Test
    fun `M omit foreground and log once W capture { outline provider throws }`(
        @StringForgery fakeErrorMessage: String
    ) {
        // Given
        val fakeError = IllegalStateException(fakeErrorMessage)
        whenever(stubSdkVersion.isAtLeastN).thenReturn(true)
        whenever(mockProvider.getOutline(any(), any())).thenThrow(fakeError)
        mockConstruction(Outline::class.java).use {
            // When
            val result = testedCapture.capture(stubView, fakeContext)

            // Then
            assertThat(result).isNull()
            mockInternalLogger.verifyLog(
                InternalLogger.Level.WARN,
                InternalLogger.Target.MAINTAINER,
                "Failed to read foreground outline",
                throwable = fakeError,
                onlyOnce = true
            )
            verifyNoInteractions(mockPixelCapture, mockRasterizer)
        }
    }
}

/** Paints inside the callback that the foreground raster draws, as a custom text view can. */
internal class ForegroundPaintingView(context: Context) : View(context) {
    override fun onDrawForeground(canvas: Canvas) = Unit
}

internal class ForwardingForegroundView(context: Context) : View(context) {
    override fun getForeground(): Drawable? = super.getForeground()
}

internal class CustomForegroundView(context: Context) : View(context) {
    override fun getForeground(): Drawable? = super.getForeground()

    override fun draw(canvas: Canvas) = super.draw(canvas)
}

internal class ForegroundLinearLayoutWithCustomOnDrawForeground(context: Context) :
    ForegroundLinearLayout(context) {
    override fun onDrawForeground(canvas: Canvas) = super.onDrawForeground(canvas)
}

internal class SuppressingForegroundView(context: Context) : View(context) {
    override fun getForeground(): Drawable? = super.getForeground()

    override fun draw(canvas: Canvas) = super.draw(canvas)

    override fun onDrawForeground(canvas: Canvas) = Unit
}

internal class PaintingColorDrawable : ColorDrawable() {
    override fun draw(canvas: Canvas) = Unit
}
