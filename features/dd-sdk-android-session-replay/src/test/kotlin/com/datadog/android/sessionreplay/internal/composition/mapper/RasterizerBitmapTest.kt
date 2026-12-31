/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition.mapper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.internal.composition.ViewTransform
import com.datadog.android.sessionreplay.utils.GlobalBounds
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.FloatForgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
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
internal class RasterizerBitmapTest {

    private val mockInternalLogger: InternalLogger = mock()
    private val mockBitmap: Bitmap = mock()
    private val mockSoftwareDrawableResolver: SoftwareDrawableResolver = mock()

    private fun backgroundView(widthPx: Int, heightPx: Int, background: Drawable): View {
        val mockView: View = mock()
        whenever(mockView.width).thenReturn(widthPx)
        whenever(mockView.height).thenReturn(heightPx)
        whenever(mockView.background).thenReturn(background)
        whenever(background.copyBounds()).thenReturn(Rect())
        return mockView
    }

    @Test
    fun `M draw the background at full size W rasterize() { within the budget }`() {
        // Given
        val mockBackground: Drawable = mock()
        whenever(mockSoftwareDrawableResolver.resolve(mockBackground)).thenReturn(mockBackground)
        val testedRasterizer = DefaultViewBackgroundRasterizer(mockInternalLogger, mockSoftwareDrawableResolver)
        val fakeSizes = mutableListOf<Pair<Int, Int>>()

        mockStatic(Bitmap::class.java).use { factory ->
            factory.`when`<Bitmap> { Bitmap.createBitmap(any<Int>(), any<Int>(), any<Bitmap.Config>()) }
                .thenAnswer {
                    fakeSizes += it.getArgument<Int>(0) to it.getArgument<Int>(1)
                    mockBitmap
                }
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val result = testedRasterizer.rasterize(backgroundView(100, 40, mockBackground))

                // Then
                assertThat(result).isSameAs(mockBitmap)
                assertThat(fakeSizes).containsExactly(100 to 40)
                verify(canvases.constructed().single()).scale(1f, 1f)
                verify(mockBackground).draw(canvases.constructed().single())
            }
        }
    }

    @Test
    fun `M draw the background scaled to the budget W rasterize() { view over the budget }`() {
        // Given
        val mockBackground: Drawable = mock()
        whenever(mockSoftwareDrawableResolver.resolve(mockBackground)).thenReturn(mockBackground)
        val testedRasterizer = DefaultViewBackgroundRasterizer(mockInternalLogger, mockSoftwareDrawableResolver)
        val fakeSizes = mutableListOf<Pair<Int, Int>>()

        mockStatic(Bitmap::class.java).use { factory ->
            factory.`when`<Bitmap> { Bitmap.createBitmap(any<Int>(), any<Int>(), any<Bitmap.Config>()) }
                .thenAnswer {
                    fakeSizes += it.getArgument<Int>(0) to it.getArgument<Int>(1)
                    mockBitmap
                }
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                testedRasterizer.rasterize(backgroundView(1080, 7200, mockBackground))

                // Then
                val (width, height) = fakeSizes.single()
                assertThat(PixelCaptureEligibility.exceedsRasterBudget(width, height)).isFalse()
                verify(canvases.constructed().single()).scale(width / 1080f, height / 7200f)
            }
        }
    }

    @Test
    fun `M restore the bounds of the live background W rasterize()`() {
        // Given
        val mockBackground: Drawable = mock()
        val fakeOriginalBounds = Rect()
        whenever(mockSoftwareDrawableResolver.resolve(mockBackground)).thenReturn(mockBackground)
        val testedRasterizer = DefaultViewBackgroundRasterizer(mockInternalLogger, mockSoftwareDrawableResolver)
        val mockView = backgroundView(100, 40, mockBackground)
        whenever(mockBackground.copyBounds()).thenReturn(fakeOriginalBounds)

        mockStatic(Bitmap::class.java).use { factory ->
            factory.`when`<Bitmap> { Bitmap.createBitmap(100, 40, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use {
                // When
                testedRasterizer.rasterize(mockView)

                // Then
                verify(mockBackground).setBounds(fakeOriginalBounds)
            }
        }
    }

    @Test
    fun `M draw the resolved drawable W rasterize() { background needs a software copy }`() {
        // Given
        val mockBackground: Drawable = mock()
        val mockSoftwareCopy: Drawable = mock()
        whenever(mockSoftwareCopy.copyBounds()).thenReturn(Rect())
        whenever(mockSoftwareDrawableResolver.resolve(mockBackground)).thenReturn(mockSoftwareCopy)
        val testedRasterizer = DefaultViewBackgroundRasterizer(mockInternalLogger, mockSoftwareDrawableResolver)

        mockStatic(Bitmap::class.java).use { factory ->
            factory.`when`<Bitmap> { Bitmap.createBitmap(100, 40, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val result = testedRasterizer.rasterize(backgroundView(100, 40, mockBackground))

                // Then
                assertThat(result).isSameAs(mockBitmap)
                verify(mockSoftwareCopy).draw(canvases.constructed().single())
                verify(mockBackground, never()).draw(any())
            }
        }
    }

    @Test
    fun `M return null without allocating W rasterize() { background cannot be drawn on a software canvas }`() {
        // Given
        val mockBackground: Drawable = mock()
        whenever(mockSoftwareDrawableResolver.resolve(mockBackground)).thenReturn(null)
        val testedRasterizer = DefaultViewBackgroundRasterizer(mockInternalLogger, mockSoftwareDrawableResolver)

        mockStatic(Bitmap::class.java).use { factory ->
            // When
            val result = testedRasterizer.rasterize(backgroundView(100, 40, mockBackground))

            // Then
            assertThat(result).isNull()
            factory.verifyNoInteractions()
        }
    }

    @Test
    fun `M return null and report once W rasterize() { background fails to draw }`() {
        // Given
        val fakeError = IllegalArgumentException("Software rendering doesn't support hardware bitmaps")
        val mockBackground: Drawable = mock()
        whenever(mockBackground.draw(any())).thenThrow(fakeError)
        whenever(mockSoftwareDrawableResolver.resolve(mockBackground)).thenReturn(mockBackground)
        val testedRasterizer = DefaultViewBackgroundRasterizer(mockInternalLogger, mockSoftwareDrawableResolver)

        mockStatic(Bitmap::class.java).use { factory ->
            factory.`when`<Bitmap> { Bitmap.createBitmap(100, 40, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use {
                // When
                val result = testedRasterizer.rasterize(backgroundView(100, 40, mockBackground))

                // Then
                assertThat(result).isNull()
                mockInternalLogger.verifyLog(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.MAINTAINER,
                    "Failed to rasterize view background for pixel-fallback capture",
                    throwable = fakeError,
                    onlyOnce = true
                )
            }
        }
    }

    @Test
    fun `M draw the icon at its bounds origin without changing its bounds W rasterize() { compound drawable }`() {
        // Given
        val mockDrawable: Drawable = mock()
        val fakeBounds = Rect().apply {
            left = 10
            top = 5
            right = 30
            bottom = 25
        }
        whenever(mockDrawable.bounds).thenReturn(fakeBounds)
        whenever(mockSoftwareDrawableResolver.resolve(mockDrawable)).thenReturn(mockDrawable)
        val testedRasterizer = DefaultCompoundDrawableRasterizer(mockInternalLogger, mockSoftwareDrawableResolver)

        mockStatic(Bitmap::class.java).use { factory ->
            factory.`when`<Bitmap> { Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val result = testedRasterizer.rasterize(mockDrawable, 20, 20)

                // Then
                assertThat(result).isSameAs(mockBitmap)
                verify(canvases.constructed().single()).translate(-10f, -5f)
                verify(mockDrawable).draw(canvases.constructed().single())
                verify(mockDrawable, never()).setBounds(any<Rect>())
            }
        }
    }

    @Test
    fun `M draw the icon scaled to the budget W rasterize() { compound drawable over the budget }`() {
        // Given
        val mockDrawable: Drawable = mock()
        whenever(mockDrawable.bounds).thenReturn(Rect())
        whenever(mockSoftwareDrawableResolver.resolve(mockDrawable)).thenReturn(mockDrawable)
        val testedRasterizer = DefaultCompoundDrawableRasterizer(mockInternalLogger, mockSoftwareDrawableResolver)
        val fakeSizes = mutableListOf<Pair<Int, Int>>()

        mockStatic(Bitmap::class.java).use { factory ->
            factory.`when`<Bitmap> { Bitmap.createBitmap(any<Int>(), any<Int>(), any<Bitmap.Config>()) }
                .thenAnswer {
                    fakeSizes += it.getArgument<Int>(0) to it.getArgument<Int>(1)
                    mockBitmap
                }
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                testedRasterizer.rasterize(mockDrawable, 4000, 4000)

                // Then
                val (width, height) = fakeSizes.single()
                assertThat(PixelCaptureEligibility.exceedsRasterBudget(width, height)).isFalse()
                verify(canvases.constructed().single()).scale(width / 4000f, height / 4000f)
            }
        }
    }

    @Test
    fun `M return null and report once W rasterize() { compound drawable fails to draw }`() {
        // Given
        val fakeError = IllegalArgumentException("Software rendering doesn't support hardware bitmaps")
        val mockDrawable: Drawable = mock()
        whenever(mockDrawable.bounds).thenReturn(Rect())
        whenever(mockDrawable.draw(any())).thenThrow(fakeError)
        whenever(mockSoftwareDrawableResolver.resolve(mockDrawable)).thenReturn(mockDrawable)
        val testedRasterizer = DefaultCompoundDrawableRasterizer(mockInternalLogger, mockSoftwareDrawableResolver)

        mockStatic(Bitmap::class.java).use { factory ->
            factory.`when`<Bitmap> { Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use {
                // When
                val result = testedRasterizer.rasterize(mockDrawable, 20, 20)

                // Then
                assertThat(result).isNull()
                mockInternalLogger.verifyLog(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.MAINTAINER,
                    "Failed to rasterize compound drawable for pixel-fallback capture",
                    throwable = fakeError,
                    onlyOnce = true
                )
            }
        }
    }

    @Test
    fun `M draw the whole view at full size W rasterize() { view within the budget }`() {
        // Given
        val mockView = drawnView(100, 40)
        val testedRasterizer = DefaultViewRasterizer(mockInternalLogger)
        val fakeSizes = mutableListOf<Pair<Int, Int>>()

        mockStatic(Bitmap::class.java).use { factory ->
            factory.`when`<Bitmap> { Bitmap.createBitmap(any<Int>(), any<Int>(), any<Bitmap.Config>()) }
                .thenAnswer {
                    fakeSizes += it.getArgument<Int>(0) to it.getArgument<Int>(1)
                    mockBitmap
                }
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val result = testedRasterizer.rasterize(mockView)

                // Then
                assertThat(result).isSameAs(mockBitmap)
                assertThat(fakeSizes).containsExactly(100 to 40)
                verify(canvases.constructed().single()).scale(1f, 1f)
                verify(mockView).draw(canvases.constructed().single())
            }
        }
    }

    @Test
    fun `M draw the whole view scaled to the budget W rasterize() { view over the budget }`() {
        // Given
        val mockView = drawnView(1080, 7200)
        val testedRasterizer = DefaultViewRasterizer(mockInternalLogger)
        val fakeSizes = mutableListOf<Pair<Int, Int>>()

        mockStatic(Bitmap::class.java).use { factory ->
            factory.`when`<Bitmap> { Bitmap.createBitmap(any<Int>(), any<Int>(), any<Bitmap.Config>()) }
                .thenAnswer {
                    fakeSizes += it.getArgument<Int>(0) to it.getArgument<Int>(1)
                    mockBitmap
                }
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                testedRasterizer.rasterize(mockView)

                // Then
                val (width, height) = fakeSizes.single()
                assertThat(PixelCaptureEligibility.exceedsRasterBudget(width, height)).isFalse()
                verify(canvases.constructed().single()).scale(width / 1080f, height / 7200f)
            }
        }
    }

    @Test
    fun `M scale before placing the transform W rasterize() { transformed bounds over the budget }`() {
        // Given
        val mockView = drawnView(100, 40)
        val fakeTransform = ViewTransform(FloatArray(9), GlobalBounds(30, 60, 1080, 7200))
        val testedRasterizer = DefaultViewRasterizer(mockInternalLogger)
        val fakeSizes = mutableListOf<Pair<Int, Int>>()

        mockStatic(Bitmap::class.java).use { factory ->
            factory.`when`<Bitmap> { Bitmap.createBitmap(any<Int>(), any<Int>(), any<Bitmap.Config>()) }
                .thenAnswer {
                    fakeSizes += it.getArgument<Int>(0) to it.getArgument<Int>(1)
                    mockBitmap
                }
            mockConstruction(Matrix::class.java).use {
                mockConstruction(Canvas::class.java).use { canvases ->
                    // When
                    testedRasterizer.rasterize(mockView, fakeTransform, true)

                    // Then
                    val (width, height) = fakeSizes.single()
                    assertThat(PixelCaptureEligibility.exceedsRasterBudget(width, height)).isFalse()
                    val mockCanvas = canvases.constructed().single()
                    inOrder(mockCanvas) {
                        verify(mockCanvas).scale(width / 1080f, height / 7200f)
                        verify(mockCanvas).translate(-30f, -60f)
                    }
                }
            }
        }
    }

    @Test
    fun `M apply the view-local clip before scrolling the content W rasterize()`() {
        // Given
        val mockView = drawnView(100, 40)
        val fakeClipBounds = Rect()
        whenever(mockView.scrollX).thenReturn(12)
        whenever(mockView.scrollY).thenReturn(34)
        whenever(mockView.clipBounds).thenReturn(fakeClipBounds)
        val testedRasterizer = DefaultViewRasterizer(mockInternalLogger)

        mockStatic(Bitmap::class.java).use { factory ->
            factory.`when`<Bitmap> { Bitmap.createBitmap(100, 40, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                testedRasterizer.rasterize(mockView)

                // Then
                val canvas = canvases.constructed().single()
                inOrder(canvas, mockView) {
                    verify(canvas).scale(1f, 1f)
                    verify(canvas).clipRect(fakeClipBounds)
                    verify(canvas).translate(-12f, -34f)
                    verify(mockView).draw(canvas)
                }
            }
        }
    }

    @Test
    fun `M recycle the bitmap, return null and report once W rasterize() { view fails to draw }`() {
        // Given
        val fakeError = IllegalArgumentException("Software rendering doesn't support hardware bitmaps")
        val mockView = drawnView(100, 40)
        whenever(mockView.draw(any())).thenThrow(fakeError)
        val testedRasterizer = DefaultViewRasterizer(mockInternalLogger)

        mockStatic(Bitmap::class.java).use { factory ->
            factory.`when`<Bitmap> { Bitmap.createBitmap(100, 40, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use {
                // When
                val result = testedRasterizer.rasterize(mockView)

                // Then
                assertThat(result).isNull()
                verify(mockBitmap).recycle()
                mockInternalLogger.verifyLog(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.MAINTAINER,
                    "Failed to rasterize view for pixel-fallback capture",
                    throwable = fakeError,
                    onlyOnce = true
                )
            }
        }
    }

    @Test
    fun `M return null without drawing W rasterize() { path outline }`(
        @Mock stubView: View,
        @Mock mockProvider: ViewOutlineProvider,
        @Mock stubSdkVersion: BuildSdkVersionProvider
    ) {
        // Given
        whenever(stubView.clipToOutline).thenReturn(true)
        whenever(stubView.outlineProvider).thenReturn(mockProvider)
        whenever(stubSdkVersion.isAtLeastN).thenReturn(true)
        val testedRasterizer = DefaultViewRasterizer(mockInternalLogger, stubSdkVersion)

        mockConstruction(Outline::class.java) { outline, _ ->
            whenever(outline.canClip()).thenReturn(true)
        }.use { outlines ->
            mockStatic(Bitmap::class.java).use { bitmaps ->
                // When
                val result = testedRasterizer.rasterize(stubView)

                // Then
                assertThat(result).isNull()
                verify(mockProvider).getOutline(stubView, outlines.constructed().single())
                bitmaps.verifyNoInteractions()
                verify(stubView, never()).draw(any())
            }
        }
    }

    @Test
    fun `M draw unclipped W rasterize() { outline is empty }`(
        @Mock mockProvider: ViewOutlineProvider,
        @Mock stubSdkVersion: BuildSdkVersionProvider,
        @IntForgery(min = 1, max = 500) fakeWidth: Int,
        @IntForgery(min = 1, max = 500) fakeHeight: Int
    ) {
        // Given
        val mockView = drawnView(fakeWidth, fakeHeight)
        whenever(mockView.clipToOutline).thenReturn(true)
        whenever(mockView.outlineProvider).thenReturn(mockProvider)
        whenever(stubSdkVersion.isAtLeastN).thenReturn(true)
        val testedRasterizer = DefaultViewRasterizer(mockInternalLogger, stubSdkVersion)

        mockConstruction(Outline::class.java) { outline, _ ->
            whenever(outline.isEmpty).thenReturn(true)
            whenever(outline.canClip()).thenReturn(true)
        }.use { outlines ->
            mockStatic(Bitmap::class.java).use { bitmaps ->
                bitmaps.`when`<Bitmap> { Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888) }
                    .thenReturn(mockBitmap)
                mockConstruction(Canvas::class.java).use { canvases ->
                    // When
                    val result = testedRasterizer.rasterize(mockView)

                    // Then
                    assertThat(result).isSameAs(mockBitmap)
                    verify(mockProvider).getOutline(mockView, outlines.constructed().single())
                    val canvas = canvases.constructed().single()
                    verify(canvas, never()).clipPath(any<Path>())
                    verify(mockView).draw(canvas)
                }
            }
        }
    }

    @Test
    fun `M draw unclipped W rasterize() { outline cannot clip }`(
        @Mock mockProvider: ViewOutlineProvider,
        @Mock stubSdkVersion: BuildSdkVersionProvider,
        @IntForgery(min = 1, max = 500) fakeWidth: Int,
        @IntForgery(min = 1, max = 500) fakeHeight: Int
    ) {
        // Given
        val mockView = drawnView(fakeWidth, fakeHeight)
        whenever(mockView.clipToOutline).thenReturn(true)
        whenever(mockView.outlineProvider).thenReturn(mockProvider)
        whenever(stubSdkVersion.isAtLeastN).thenReturn(true)
        val testedRasterizer = DefaultViewRasterizer(mockInternalLogger, stubSdkVersion)

        mockConstruction(Outline::class.java) { outline, _ ->
            whenever(outline.isEmpty).thenReturn(false)
            whenever(outline.canClip()).thenReturn(false)
        }.use { outlines ->
            mockStatic(Bitmap::class.java).use { bitmaps ->
                bitmaps.`when`<Bitmap> { Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888) }
                    .thenReturn(mockBitmap)
                mockConstruction(Canvas::class.java).use { canvases ->
                    // When
                    val result = testedRasterizer.rasterize(mockView)

                    // Then
                    assertThat(result).isSameAs(mockBitmap)
                    verify(mockProvider).getOutline(mockView, outlines.constructed().single())
                    val canvas = canvases.constructed().single()
                    verify(canvas, never()).clipPath(any<Path>())
                    verify(mockView).draw(canvas)
                }
            }
        }
    }

    @Test
    fun `M return null without drawing W rasterize() { outline clipping on API 23 }`(
        @Mock stubView: View,
        @Mock mockProvider: ViewOutlineProvider,
        @Mock stubSdkVersion: BuildSdkVersionProvider
    ) {
        // Given
        whenever(stubView.clipToOutline).thenReturn(true)
        whenever(stubView.outlineProvider).thenReturn(mockProvider)
        whenever(stubSdkVersion.isAtLeastN).thenReturn(false)
        val testedRasterizer = DefaultViewRasterizer(mockInternalLogger, stubSdkVersion)

        mockConstruction(Outline::class.java) { outline, _ ->
            whenever(outline.isEmpty).thenReturn(false)
            whenever(outline.canClip()).thenReturn(true)
        }.use { outlines ->
            mockStatic(Bitmap::class.java).use { bitmaps ->
                // When
                val result = testedRasterizer.rasterize(stubView)

                // Then
                assertThat(result).isNull()
                val mockOutline = outlines.constructed().single()
                verify(mockProvider).getOutline(stubView, mockOutline)
                verify(mockOutline, never()).getRect(any())
                verify(mockOutline, never()).radius
                bitmaps.verifyNoInteractions()
                verify(stubView, never()).draw(any())
            }
        }
    }

    @Test
    fun `M draw unclipped W rasterize() { ignored outline on API 23 }`(
        @Mock mockProvider: ViewOutlineProvider,
        @Mock stubSdkVersion: BuildSdkVersionProvider,
        @BoolForgery fakeEmpty: Boolean,
        @IntForgery(min = 1, max = 500) fakeWidth: Int,
        @IntForgery(min = 1, max = 500) fakeHeight: Int
    ) {
        // Given
        val mockView = drawnView(fakeWidth, fakeHeight)
        whenever(mockView.clipToOutline).thenReturn(true)
        whenever(mockView.outlineProvider).thenReturn(mockProvider)
        whenever(stubSdkVersion.isAtLeastN).thenReturn(false)
        val testedRasterizer = DefaultViewRasterizer(mockInternalLogger, stubSdkVersion)

        mockConstruction(Outline::class.java) { outline, _ ->
            whenever(outline.isEmpty).thenReturn(fakeEmpty)
            whenever(outline.canClip()).thenReturn(fakeEmpty)
        }.use { outlines ->
            mockStatic(Bitmap::class.java).use { bitmaps ->
                bitmaps.`when`<Bitmap> { Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888) }
                    .thenReturn(mockBitmap)
                mockConstruction(Canvas::class.java).use { canvases ->
                    // When
                    val result = testedRasterizer.rasterize(mockView)

                    // Then
                    assertThat(result).isSameAs(mockBitmap)
                    val mockOutline = outlines.constructed().single()
                    verify(mockProvider).getOutline(mockView, mockOutline)
                    verify(mockOutline, never()).getRect(any())
                    verify(mockOutline, never()).radius
                    val canvas = canvases.constructed().single()
                    verify(canvas, never()).clipPath(any<Path>())
                    verify(mockView).draw(canvas)
                }
            }
        }
    }

    @Test
    fun `M draw unclipped W rasterize() { software rendered attached view }`(
        @Mock mockProvider: ViewOutlineProvider,
        @Mock stubSdkVersion: BuildSdkVersionProvider,
        @IntForgery(min = 1, max = 500) fakeWidth: Int,
        @IntForgery(min = 1, max = 500) fakeHeight: Int
    ) {
        // Given
        val mockView = drawnView(fakeWidth, fakeHeight)
        whenever(mockView.clipToOutline).thenReturn(true)
        whenever(mockView.outlineProvider).thenReturn(mockProvider)
        whenever(mockView.isAttachedToWindow).thenReturn(true)
        whenever(mockView.isHardwareAccelerated).thenReturn(false)
        whenever(stubSdkVersion.isAtLeastN).thenReturn(true)
        val testedRasterizer = DefaultViewRasterizer(mockInternalLogger, stubSdkVersion)

        mockStatic(Bitmap::class.java).use { bitmaps ->
            bitmaps.`when`<Bitmap> { Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val result = testedRasterizer.rasterize(mockView)

                // Then
                assertThat(result).isSameAs(mockBitmap)
                verifyNoInteractions(mockProvider)
                val canvas = canvases.constructed().single()
                verify(canvas, never()).clipPath(any<Path>())
                verify(mockView).draw(canvas)
            }
        }
    }

    @Test
    fun `M draw unclipped W rasterize() { software layer ancestor }`(
        @Mock mockProvider: ViewOutlineProvider,
        @Mock stubSdkVersion: BuildSdkVersionProvider,
        @BoolForgery fakeDirectParent: Boolean,
        @IntForgery(min = 1, max = 500) fakeWidth: Int,
        @IntForgery(min = 1, max = 500) fakeHeight: Int
    ) {
        // Given
        val mockSoftwareAncestor: ViewGroup = mock()
        whenever(mockSoftwareAncestor.layerType).thenReturn(View.LAYER_TYPE_SOFTWARE)
        val mockView = drawnView(fakeWidth, fakeHeight)
        if (fakeDirectParent) {
            whenever(mockView.parent).thenReturn(mockSoftwareAncestor)
        } else {
            val mockIntermediateParent: ViewGroup = mock()
            whenever(mockIntermediateParent.layerType).thenReturn(View.LAYER_TYPE_NONE)
            whenever(mockIntermediateParent.parent).thenReturn(mockSoftwareAncestor)
            whenever(mockView.parent).thenReturn(mockIntermediateParent)
        }
        whenever(mockView.clipToOutline).thenReturn(true)
        whenever(mockView.outlineProvider).thenReturn(mockProvider)
        whenever(stubSdkVersion.isAtLeastN).thenReturn(true)
        val testedRasterizer = DefaultViewRasterizer(mockInternalLogger, stubSdkVersion)

        mockStatic(Bitmap::class.java).use { bitmaps ->
            bitmaps.`when`<Bitmap> { Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888) }
                .thenReturn(mockBitmap)
            mockConstruction(Canvas::class.java).use { canvases ->
                // When
                val result = testedRasterizer.rasterize(mockView)

                // Then
                assertThat(result).isSameAs(mockBitmap)
                verifyNoInteractions(mockProvider)
                val canvas = canvases.constructed().single()
                verify(canvas, never()).clipPath(any<Path>())
                verify(mockView).draw(canvas)
            }
        }
    }

    @Test
    fun `M clip to outline W rasterize() { own software layer without software ancestor }`(
        @Mock mockProvider: ViewOutlineProvider,
        @Mock stubSdkVersion: BuildSdkVersionProvider,
        @IntForgery(min = 1, max = 500) fakeWidth: Int,
        @IntForgery(min = 1, max = 500) fakeHeight: Int,
        @FloatForgery(min = 1f, max = 50f) fakeRadius: Float
    ) {
        // Given
        val mockParent: ViewGroup = mock()
        whenever(mockParent.layerType).thenReturn(View.LAYER_TYPE_NONE)
        val mockView = drawnView(fakeWidth, fakeHeight)
        whenever(mockView.layerType).thenReturn(View.LAYER_TYPE_SOFTWARE)
        whenever(mockView.parent).thenReturn(mockParent)
        whenever(mockView.clipToOutline).thenReturn(true)
        whenever(mockView.outlineProvider).thenReturn(mockProvider)
        whenever(stubSdkVersion.isAtLeastN).thenReturn(true)
        val testedRasterizer = DefaultViewRasterizer(mockInternalLogger, stubSdkVersion)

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
            mockConstruction(Path::class.java).use { paths ->
                mockStatic(Bitmap::class.java).use { bitmaps ->
                    bitmaps.`when`<Bitmap> { Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888) }
                        .thenReturn(mockBitmap)
                    mockConstruction(Canvas::class.java).use { canvases ->
                        // When
                        val result = testedRasterizer.rasterize(mockView)

                        // Then
                        assertThat(result).isSameAs(mockBitmap)
                        verify(mockProvider).getOutline(mockView, outlines.constructed().single())
                        val canvas = canvases.constructed().single()
                        verify(canvas).clipPath(paths.constructed().single())
                        verify(mockView).draw(canvas)
                    }
                }
            }
        }
    }

    private fun drawnView(widthPx: Int, heightPx: Int): View {
        val mockView: View = mock()
        whenever(mockView.width).thenReturn(widthPx)
        whenever(mockView.height).thenReturn(heightPx)
        return mockView
    }
}
