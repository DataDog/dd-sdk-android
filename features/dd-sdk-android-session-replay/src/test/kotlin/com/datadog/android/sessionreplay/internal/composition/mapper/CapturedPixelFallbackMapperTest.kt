/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition.mapper

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.util.DisplayMetrics
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ListView
import android.widget.ScrollView
import androidx.recyclerview.widget.RecyclerView
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.composition.DefaultCapturedIdentityFactory
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCapture
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCaptureSink
import com.datadog.android.sessionreplay.utils.ColorStringFormatter
import com.datadog.android.sessionreplay.utils.DrawableToColorMapper
import com.datadog.android.sessionreplay.utils.GlobalBounds
import com.datadog.android.sessionreplay.utils.ViewBoundsResolver
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.atomic.AtomicReference

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class CapturedPixelFallbackMapperTest {

    private val mockFallbackMapper: CapturedViewMapper<View> = mock()
    private val mockViewBoundsResolver: ViewBoundsResolver = mock()
    private val mockInternalLogger: InternalLogger = mock()
    private val mockBitmap: Bitmap = mock()
    private val fakeViewRasterizer = ViewRasterizer { mockBitmap }
    private val testedMapper = CapturedPixelFallbackMapper(
        fallbackMapper = mockFallbackMapper,
        internalLogger = mockInternalLogger,
        viewBoundsResolver = mockViewBoundsResolver,
        viewRasterizer = fakeViewRasterizer,
        canMaskText = true
    )
    private val testedContainerMapper = CapturedPixelFallbackMapper(
        fallbackMapper = mockFallbackMapper,
        internalLogger = mockInternalLogger,
        viewBoundsResolver = mockViewBoundsResolver,
        viewRasterizer = fakeViewRasterizer,
        canMaskText = true,
        capturesContainers = true
    )

    private fun mappingContext(
        imagePrivacy: ImagePrivacy,
        sink: PendingPixelCaptureSink = PendingPixelCaptureSink.NoOp,
        scope: String = "scope"
    ): CapturedMappingContext {
        val factory = DefaultCapturedIdentityFactory(RumViewIdentityScope(scope))
        val owner = factory.view(factory.window("window"), "owner")
        return CapturedMappingContext(
            identityFactory = factory,
            ownerIdentity = owner,
            screenDensity = 1f,
            imagePrivacy = imagePrivacy,
            textAndInputPrivacy = TextAndInputPrivacy.MASK_SENSITIVE_INPUTS,
            pendingPixelCaptureSink = sink
        )
    }

    // A custom view stands for one drawing in onDraw(), unlike a bare View that has nothing to draw.
    private fun eligibleView(
        width: Int = 100,
        height: Int = 100,
        mockView: View = mock<CustomDrawnView>()
    ): View {
        val resources: Resources = mock()
        val displayMetrics = DisplayMetrics().apply {
            widthPixels = 1000
            heightPixels = 1000
        }
        whenever(mockView.width).thenReturn(width)
        whenever(mockView.height).thenReturn(height)
        whenever(mockView.resources).thenReturn(resources)
        whenever(resources.displayMetrics).thenReturn(displayMetrics)
        whenever(mockView.getGlobalVisibleRect(any())).thenAnswer { invocation ->
            val rect = invocation.getArgument<Rect>(0)
            rect.set(0, 0, width, height)
            true
        }
        return mockView
    }

    @ParameterizedTest
    @CsvSource(
        "false, false, false, MASK_NONE",
        "false, false, true, MASK_NONE",
        "false, true, false, MASK_NONE",
        "false, true, true, MASK_NONE",
        "true, false, false, MASK_NONE",
        "true, false, true, MASK_NONE",
        "true, true, false, MASK_NONE",
        "true, true, true, MASK_NONE",
        "false, true, true, MASK_LARGE_ONLY",
        "true, true, true, MASK_LARGE_ONLY"
    )
    fun `M capture image content with or without a background W map or capture`(
        fakeButton: Boolean,
        fakeBackground: Boolean,
        fakeCapture: Boolean,
        fakePrivacy: ImagePrivacy
    ) {
        // Given
        val stubImage = imageView(fakeButton, fakeBackground)
        val mockRasterizer: ViewRasterizer = mock()
        whenever(mockRasterizer.rasterize(stubImage)).thenReturn(mockBitmap)
        val testedImageMapper = imageFallbackMapper(mockRasterizer)
        val fakePending = mutableListOf<PendingPixelCapture>()
        val fakeContext = mappingContext(fakePrivacy, PendingPixelCaptureSink(fakePending::add))
            .copy(bounds = CapturedBounds(10, 20, 50, 50))

        // When
        val fakeResult = if (fakeCapture) {
            val fakeCopy = testedImageMapper.capture(stubImage, fakeContext)
            assertThat(fakeCopy.isTerminal).isTrue()
            fakeCopy.map(fakeContext)
        } else {
            testedImageMapper.map(stubImage, fakeContext)
        } as CapturedViewMapperResult.Wireframes

        // Then
        val fakePixel = fakeResult.wireframes.single() as CapturedWireframe.Pixel
        assertThat(fakePixel.bounds).isEqualTo(fakeContext.bounds)
        assertThat(fakePixel.resource).isEqualTo(PixelResource.Unresolved)
        assertThat(fakeResult.isTerminal).isTrue()
        assertThat(fakePending).containsExactly(
            PendingPixelCapture(
                fakePixel.identity,
                fakeContext.ownerIdentity,
                mockBitmap,
                skipsTextDetection = false
            )
        )
        verify(mockRasterizer).rasterize(stubImage)
    }

    @ParameterizedTest
    @CsvSource(
        "false, MASK_ALL, 50",
        "true, MASK_ALL, 50",
        "false, MASK_LARGE_ONLY, 200",
        "true, MASK_LARGE_ONLY, 200"
    )
    fun `M mask image content even with a solid background W capture`(
        fakeButton: Boolean,
        fakePrivacy: ImagePrivacy,
        fakeSize: Int
    ) {
        // Given
        val stubImage = imageView(fakeButton, true, fakeSize)
        val mockRasterizer: ViewRasterizer = mock()
        val testedImageMapper = imageFallbackMapper(mockRasterizer)
        val fakePending = mutableListOf<PendingPixelCapture>()
        val fakeContext = mappingContext(fakePrivacy, PendingPixelCaptureSink(fakePending::add))
            .copy(bounds = CapturedBounds(0, 0, fakeSize.toLong(), fakeSize.toLong()))

        // When
        val fakeResult = testedImageMapper.capture(stubImage, fakeContext).map(fakeContext)
            as CapturedViewMapperResult.Wireframes

        // Then
        val fakePlaceholder = fakeResult.wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(fakePlaceholder.bounds).isEqualTo(fakeContext.bounds)
        assertThat(fakeResult.isTerminal).isTrue()
        assertThat(fakePending).isEmpty()
        verifyNoInteractions(mockRasterizer)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M retain background only capture W capture { image has no drawable }`(fakeButton: Boolean) {
        // Given
        val stubImage = imageView(fakeButton, true)
        whenever(stubImage.drawable).thenReturn(null)
        val mockRasterizer: ViewRasterizer = mock()
        val testedImageMapper = imageFallbackMapper(mockRasterizer)
        val fakeContext = mappingContext(ImagePrivacy.MASK_ALL).copy(bounds = CapturedBounds(0, 0, 50, 50))

        // When
        val fakeCopy = testedImageMapper.capture(stubImage, fakeContext)
        val fakeResult = fakeCopy.map(fakeContext) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(fakeCopy.isOcclusionBounded).isTrue()
        assertThat(fakeCopy.hasOpaqueBackground).isTrue()
        assertThat(fakeResult.wireframes.single()).isInstanceOf(CapturedWireframe.Shape::class.java)
        verifyNoInteractions(mockRasterizer)
    }

    private fun emptyLeaf(kind: EmptyLeafKind): View {
        val mockLeaf: View = when (kind) {
            EmptyLeafKind.PLAIN_VIEW,
            EmptyLeafKind.PLAIN_VIEW_TRANSPARENT_BACKGROUND,
            EmptyLeafKind.PLAIN_VIEW_FOREGROUND -> mock<View>()
            EmptyLeafKind.IMAGE_VIEW,
            EmptyLeafKind.IMAGE_VIEW_TRANSPARENT_BACKGROUND,
            EmptyLeafKind.IMAGE_VIEW_FOREGROUND -> mock<ImageView>()
            EmptyLeafKind.IMAGE_BUTTON -> mock<ImageButton>()
            // AppCompat inflates an ImageView as a subclass.
            EmptyLeafKind.IMAGE_VIEW_SUBCLASS -> mock<CustomImageView>()
        }
        if (kind == EmptyLeafKind.PLAIN_VIEW_TRANSPARENT_BACKGROUND ||
            kind == EmptyLeafKind.IMAGE_VIEW_TRANSPARENT_BACKGROUND
        ) {
            val stubBackground: ColorDrawable = mock()
            whenever(stubBackground.alpha).thenReturn(0)
            whenever(mockLeaf.background).thenReturn(stubBackground)
        }
        // The foreground is captured on its own layer, so it does not make the view paint here.
        if (kind == EmptyLeafKind.PLAIN_VIEW_FOREGROUND || kind == EmptyLeafKind.IMAGE_VIEW_FOREGROUND) {
            whenever(mockLeaf.foreground).thenReturn(mock<Drawable>())
        }
        return eligibleView(mockView = mockLeaf)
    }

    private fun paintingLeaf(kind: PaintingLeafKind): View {
        val mockLeaf: View = when (kind) {
            // A subclass may draw in onDraw().
            PaintingLeafKind.VIEW_SUBCLASS -> mock<CustomDrawnView>()
            PaintingLeafKind.VIEW_DRAWABLE_BACKGROUND,
            PaintingLeafKind.VIEW_VISIBLE_COLOR_BACKGROUND -> mock<View>()
        }
        when (kind) {
            // A gradient divider or scrim.
            PaintingLeafKind.VIEW_DRAWABLE_BACKGROUND -> whenever(mockLeaf.background).thenReturn(mock<Drawable>())
            PaintingLeafKind.VIEW_VISIBLE_COLOR_BACKGROUND -> {
                val stubBackground: ColorDrawable = mock()
                whenever(stubBackground.alpha).thenReturn(0xFF)
                whenever(mockLeaf.background).thenReturn(stubBackground)
            }
            PaintingLeafKind.VIEW_SUBCLASS -> Unit
        }
        return eligibleView(mockView = mockLeaf)
    }

    private fun imageView(fakeButton: Boolean, fakeBackground: Boolean, fakeSize: Int = 50): ImageView {
        val stubImage = if (fakeButton) mock<ImageButton>() else mock<ImageView>()
        eligibleView(fakeSize, fakeSize, stubImage)
        val stubDrawable: Drawable = mock()
        whenever(stubImage.drawable).thenReturn(stubDrawable)
        if (fakeBackground) {
            val stubBackground: ColorDrawable = mock()
            whenever(stubBackground.opacity).thenReturn(PixelFormat.OPAQUE)
            whenever(stubImage.background).thenReturn(stubBackground)
        }
        return stubImage
    }

    private fun imageFallbackMapper(mockRasterizer: ViewRasterizer): CapturedPixelFallbackMapper {
        val mockColorMapper: DrawableToColorMapper = mock()
        whenever(mockColorMapper.mapDrawableToColor(any(), any())).thenReturn(0xff112233.toInt())
        return CapturedPixelFallbackMapper(
            fallbackMapper = CapturedViewGroupFallbackMapper(
                backgroundShapeStyleResolver = CapturedBackgroundShapeStyleResolver(
                    internalLogger = mockInternalLogger,
                    drawableToColorMapper = mockColorMapper
                )
            ),
            internalLogger = mockInternalLogger,
            viewRasterizer = mockRasterizer,
            canMaskText = true
        )
    }

    @Test
    fun `M retain copied background coverage W capture { solid background }`() {
        // Given
        val mockView = eligibleView()
        val mockBackground: ColorDrawable = mock()
        val mockColorMapper: DrawableToColorMapper = mock()
        val mockFormatter: ColorStringFormatter = mock()
        val mockRasterizer: ViewRasterizer = mock()
        val fakeContext = mappingContext(ImagePrivacy.MASK_ALL)
        whenever(mockView.background).thenReturn(mockBackground)
        whenever(mockBackground.opacity).thenReturn(PixelFormat.OPAQUE)
        whenever(mockColorMapper.mapDrawableToColor(mockBackground, mockInternalLogger)).thenReturn(0xFF112233.toInt())
        whenever(mockFormatter.formatColorAsHexString(0xFF112233.toInt())).thenReturn("#112233FF")
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockView, 1f))
            .thenReturn(GlobalBounds(0, 0, 100, 100))
        val testedCopyingMapper = CapturedPixelFallbackMapper(
            fallbackMapper = CapturedViewGroupFallbackMapper(
                viewBoundsResolver = mockViewBoundsResolver,
                backgroundShapeStyleResolver = CapturedBackgroundShapeStyleResolver(
                    mockInternalLogger,
                    mockFormatter,
                    mockColorMapper
                )
            ),
            internalLogger = mockInternalLogger,
            viewRasterizer = mockRasterizer
        )
        val fakeCopy = testedCopyingMapper.capture(mockView, fakeContext)
        whenever(mockView.background).thenReturn(null)
        clearInvocations(mockView, mockBackground, mockViewBoundsResolver, mockColorMapper)
        val fakeResult = AtomicReference<CapturedViewMapperResult>()

        // When
        Thread { fakeResult.set(fakeCopy.map(fakeContext)) }.apply {
            start()
            join()
        }

        // Then
        assertThat(fakeCopy.isOcclusionBounded).isTrue()
        assertThat(fakeCopy.hasOpaqueBackground).isTrue()
        val fakeShape = (fakeResult.get() as CapturedViewMapperResult.Wireframes).wireframes.single()
            as CapturedWireframe.Shape
        assertThat(fakeShape.style?.backgroundColor).isEqualTo("#112233FF")
        verifyNoInteractions(mockView, mockBackground, mockViewBoundsResolver, mockColorMapper, mockRasterizer)
    }

    @Test
    fun `M delegate to fallback W map { view will not draw }`(@StringForgery fakeScope: String) {
        // Given: a plain layout container - no background, no overridden onDraw - exactly what
        // ConstraintLayout, ScrollView, LinearLayout, etc. report when they have no background.
        val mockView = eligibleView()
        whenever(mockView.willNotDraw()).thenReturn(true)
        val mappingContext = mappingContext(ImagePrivacy.MASK_ALL, scope = fakeScope)

        // When
        testedMapper.map(mockView, mappingContext)

        // Then: never even considered for a placeholder or pixel capture.
        verify(mockFallbackMapper).map(mockView, mappingContext)
        verifyNoInteractions(mockViewBoundsResolver)
    }

    @ParameterizedTest
    @EnumSource(EmptyLeafKind::class)
    fun `M delegate to fallback without capturing W map and capture { empty leaf view }`(
        fakeLeaf: EmptyLeafKind,
        forge: Forge
    ) {
        // Given: a transparent touch overlay, spacer or empty image slot. Such a view reports
        // willNotDraw() == false, yet it paints nothing and must not hide what is under it.
        val mockEmptyLeaf = emptyLeaf(fakeLeaf)
        val mockRasterizer: ViewRasterizer = mock()
        val testedMapperWithMockRasterizer = CapturedPixelFallbackMapper(
            fallbackMapper = mockFallbackMapper,
            internalLogger = mockInternalLogger,
            viewBoundsResolver = mockViewBoundsResolver,
            viewRasterizer = mockRasterizer,
            canMaskText = true
        )
        val fakeFallbackData = CapturedViewData.Mapped(CapturedViewMapperResult.None)
        whenever(mockFallbackMapper.map(any(), any())).thenReturn(CapturedViewMapperResult.None)
        whenever(mockFallbackMapper.capture(any(), any())).thenReturn(fakeFallbackData)
        val mappingContext = mappingContext(forge.aValueFrom(ImagePrivacy::class.java))

        // When
        val mapped = testedMapperWithMockRasterizer.map(mockEmptyLeaf, mappingContext)
        val captured = testedMapperWithMockRasterizer.capture(mockEmptyLeaf, mappingContext)

        // Then
        assertThat(mapped).isSameAs(CapturedViewMapperResult.None)
        assertThat(captured).isSameAs(fakeFallbackData)
        verifyNoInteractions(mockRasterizer, mockViewBoundsResolver)
    }

    @ParameterizedTest
    @EnumSource(PaintingLeafKind::class)
    fun `M still capture W map { leaf view that may paint }`(fakeLeaf: PaintingLeafKind) {
        // Given
        val mockPaintingLeaf = paintingLeaf(fakeLeaf)
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockPaintingLeaf, 1f))
            .thenReturn(GlobalBounds(0, 0, 100, 100))
        val registered = mutableListOf<PendingPixelCapture>()
        val mappingContext = mappingContext(
            ImagePrivacy.MASK_NONE,
            sink = PendingPixelCaptureSink { registered += it }
        )

        // When
        val result = testedMapper.map(mockPaintingLeaf, mappingContext) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
        assertThat(registered).hasSize(1)
    }

    @Test
    fun `M delegate to fallback W map { edge-effect-only container with no background }`(
        @StringForgery fakeScope: String
    ) {
        // Given: a real ScrollView always reports willNotDraw() == false (its onDraw()/draw()
        // override exists solely for the overscroll edge-glow), even with no background of its
        // own - exactly the case that used to turn every scrollable screen into one giant
        // full-bounds placeholder covering all of its real children underneath.
        val mockScrollView: ScrollView = mock()
        whenever(mockScrollView.width).thenReturn(100)
        whenever(mockScrollView.height).thenReturn(100)
        val mappingContext = mappingContext(ImagePrivacy.MASK_ALL, scope = fakeScope)

        // When
        testedContainerMapper.map(mockScrollView, mappingContext)

        // Then: never even considered for a placeholder or pixel capture.
        verify(mockFallbackMapper).map(mockScrollView, mappingContext)
        verifyNoInteractions(mockViewBoundsResolver)
    }

    @Test
    fun `M still consider for capture W map { edge-effect-only container with a real background }`(
        @StringForgery fakeScope: String
    ) {
        // Given: a ScrollView someone explicitly gave a (non-solid) background to - that
        // background is genuine, persistent content, so it must not be waved through as if it
        // were an ordinary backgroundless scrolling container.
        val mockScrollView: ScrollView = mock()
        val mockDrawable: Drawable = mock()
        eligibleView(mockView = mockScrollView)
        whenever(mockScrollView.background).thenReturn(mockDrawable)
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockScrollView, 1f))
            .thenReturn(GlobalBounds(0, 0, 100, 100))
        val registered = mutableListOf<PendingPixelCapture>()
        val mappingContext = mappingContext(
            ImagePrivacy.MASK_NONE,
            sink = PendingPixelCaptureSink { registered += it },
            scope = fakeScope
        )

        // When
        val result = testedContainerMapper.map(mockScrollView, mappingContext) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
        assertThat(registered).hasSize(1)
    }

    @Test
    fun `M delegate to fallback and keep the children W map { image privacy masks a container }`(
        forge: Forge
    ) {
        // Given
        val fakePrivacy = forge.anElementFrom(ImagePrivacy.MASK_ALL, ImagePrivacy.MASK_LARGE_ONLY)
        val mockContainer: ViewGroup = mock()
        val mockRasterizer: ViewRasterizer = mock()
        val testedMapperWithMockRasterizer = CapturedPixelFallbackMapper(
            fallbackMapper = mockFallbackMapper,
            internalLogger = mockInternalLogger,
            viewBoundsResolver = mockViewBoundsResolver,
            viewRasterizer = mockRasterizer,
            capturesContainers = true
        )
        eligibleView(mockView = mockContainer)
        whenever(mockContainer.background).thenReturn(mock<Drawable>())
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockContainer, 1f))
            .thenReturn(GlobalBounds(0, 0, 1000, 500))
        whenever(mockFallbackMapper.map(any(), any())).thenReturn(CapturedViewMapperResult.None)

        // When
        val result = testedMapperWithMockRasterizer.map(mockContainer, mappingContext(fakePrivacy))

        // Then
        assertThat(result).isSameAs(CapturedViewMapperResult.None)
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M delegate to fallback W map { list view with no background }`() {
        // Given
        val mockListView: ListView = mock()
        eligibleView(mockView = mockListView)
        val mappingContext = mappingContext(ImagePrivacy.MASK_NONE)

        // When
        testedContainerMapper.map(mockListView, mappingContext)

        // Then
        verify(mockFallbackMapper).map(mockListView, mappingContext)
        verifyNoInteractions(mockViewBoundsResolver)
    }

    @Test
    fun `M delegate to fallback W map { subclass of RecyclerView with no background }`() {
        // Given
        val mockRecyclerView: CustomRecyclerView = mock()
        eligibleView(mockView = mockRecyclerView)
        val mappingContext = mappingContext(ImagePrivacy.MASK_NONE)

        // When
        testedContainerMapper.map(mockRecyclerView, mappingContext)

        // Then
        verify(mockFallbackMapper).map(mockRecyclerView, mappingContext)
        verifyNoInteractions(mockViewBoundsResolver)
    }

    @Test
    fun `M delegate to fallback without capturing W map and capture { container }`() {
        // Given
        val mockContainer: ViewGroup = mock()
        val mockRasterizer: ViewRasterizer = mock()
        val testedMapperWithMockRasterizer = CapturedPixelFallbackMapper(
            fallbackMapper = mockFallbackMapper,
            internalLogger = mockInternalLogger,
            viewBoundsResolver = mockViewBoundsResolver,
            viewRasterizer = mockRasterizer
        )
        eligibleView(mockView = mockContainer)
        val fakeFallbackData = CapturedViewData.Mapped(CapturedViewMapperResult.None)
        whenever(mockFallbackMapper.map(any(), any())).thenReturn(CapturedViewMapperResult.None)
        whenever(mockFallbackMapper.capture(any(), any())).thenReturn(fakeFallbackData)
        val mappingContext = mappingContext(ImagePrivacy.MASK_NONE)

        // When
        val mapped = testedMapperWithMockRasterizer.map(mockContainer, mappingContext)
        val captured = testedMapperWithMockRasterizer.capture(mockContainer, mappingContext)

        // Then
        assertThat(mapped).isSameAs(CapturedViewMapperResult.None)
        assertThat(captured).isSameAs(fakeFallbackData)
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M consider for capture W map { container that is not a scrolling list, containers captured }`() {
        // Given
        val mockContainer: ViewGroup = mock()
        eligibleView(mockView = mockContainer)
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockContainer, 1f))
            .thenReturn(GlobalBounds(0, 0, 100, 100))
        val mappingContext = mappingContext(ImagePrivacy.MASK_NONE)

        // When
        val result = testedContainerMapper.map(mockContainer, mappingContext) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
    }

    @Test
    fun `M delegate to fallback without capturing W map and capture { composition host }`() {
        // Given
        val mockHost: ViewGroup = mock()
        val mockRasterizer: ViewRasterizer = mock()
        val testedHostMapper = CapturedPixelFallbackMapper(
            fallbackMapper = mockFallbackMapper,
            internalLogger = mockInternalLogger,
            viewBoundsResolver = mockViewBoundsResolver,
            viewRasterizer = mockRasterizer,
            capturesContainers = true
        )
        eligibleView(mockView = mockHost)
        val fakeFallbackData = CapturedViewData.Mapped(CapturedViewMapperResult.None)
        whenever(mockFallbackMapper.map(any(), any())).thenReturn(CapturedViewMapperResult.None)
        whenever(mockFallbackMapper.capture(any(), any())).thenReturn(fakeFallbackData)
        val mappingContext = mappingContext(ImagePrivacy.MASK_NONE).copy(isCompositionHost = true)

        // When
        val mapped = testedHostMapper.map(mockHost, mappingContext)
        val captured = testedHostMapper.capture(mockHost, mappingContext)

        // Then
        assertThat(mapped).isSameAs(CapturedViewMapperResult.None)
        assertThat(captured).isSameAs(fakeFallbackData)
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M compute the fallback once W capture { view needs pixels }`() {
        // Given
        val mockView = eligibleView()
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockView, 1f))
            .thenReturn(GlobalBounds(0, 0, 100, 100))
        whenever(mockFallbackMapper.capture(any(), any()))
            .thenReturn(CapturedViewData.Mapped(CapturedViewMapperResult.None))
        val mappingContext = mappingContext(ImagePrivacy.MASK_NONE)

        // When
        val captured = testedMapper.capture(mockView, mappingContext)

        // Then
        val result = captured.map(mappingContext) as CapturedViewMapperResult.Wireframes
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
        verify(mockFallbackMapper).capture(mockView, mappingContext)
        verify(mockFallbackMapper, never()).map(any(), any())
    }

    @Test
    fun `M reuse the fallback result W capture { rasterization fails }`() {
        // Given
        val mockView = eligibleView()
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockView, 1f))
            .thenReturn(GlobalBounds(0, 0, 100, 100))
        val fakeFallbackData = CapturedViewData.Mapped(CapturedViewMapperResult.None)
        whenever(mockFallbackMapper.capture(any(), any())).thenReturn(fakeFallbackData)
        val testedMapperWithFailingRasterizer = CapturedPixelFallbackMapper(
            fallbackMapper = mockFallbackMapper,
            internalLogger = mockInternalLogger,
            viewBoundsResolver = mockViewBoundsResolver,
            viewRasterizer = ViewRasterizer { null },
            canMaskText = true
        )
        val mappingContext = mappingContext(ImagePrivacy.MASK_NONE)

        // When
        val captured = testedMapperWithFailingRasterizer.capture(mockView, mappingContext)

        // Then
        assertThat(captured.map(mappingContext)).isSameAs(CapturedViewMapperResult.None)
        verify(mockFallbackMapper).capture(mockView, mappingContext)
        verify(mockFallbackMapper, never()).map(any(), any())
    }

    @Test
    fun `M emit a placeholder without drawing W map { text cannot be masked }`() {
        // Given
        val mockView = eligibleView()
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockView, 1f))
            .thenReturn(GlobalBounds(0, 0, 100, 100))
        val mockRasterizer: ViewRasterizer = mock()
        val registered = mutableListOf<PendingPixelCapture>()
        val mappingContext = mappingContext(ImagePrivacy.MASK_NONE, PendingPixelCaptureSink(registered::add))
        val testedMapperWithoutTextMasking = CapturedPixelFallbackMapper(
            fallbackMapper = mockFallbackMapper,
            internalLogger = mockInternalLogger,
            viewBoundsResolver = mockViewBoundsResolver,
            viewRasterizer = mockRasterizer
        )

        // When
        val result = testedMapperWithoutTextMasking.map(mockView, mappingContext)
            as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.isTerminal).isTrue()
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        verifyNoInteractions(mockRasterizer)
        assertThat(registered).isEmpty()
    }

    @Test
    fun `M emit a placeholder without drawing W capture { text cannot be masked }`() {
        // Given
        val mockView = eligibleView()
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockView, 1f))
            .thenReturn(GlobalBounds(0, 0, 100, 100))
        whenever(mockFallbackMapper.capture(any(), any()))
            .thenReturn(CapturedViewData.Mapped(CapturedViewMapperResult.None))
        val mockRasterizer: ViewRasterizer = mock()
        val mappingContext = mappingContext(ImagePrivacy.MASK_NONE)
        val testedMapperWithoutTextMasking = CapturedPixelFallbackMapper(
            fallbackMapper = mockFallbackMapper,
            internalLogger = mockInternalLogger,
            viewBoundsResolver = mockViewBoundsResolver,
            viewRasterizer = mockRasterizer
        )

        // When
        val captured = testedMapperWithoutTextMasking.capture(mockView, mappingContext)

        // Then
        assertThat(captured.isTerminal).isTrue()
        val result = captured.map(mappingContext) as CapturedViewMapperResult.Wireframes
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M delegate to fallback without drawing W map { text cannot be masked, view too large }`() {
        // Given: 1000x1000 screen, 8x cap = 8,000,000px - this view is 12,000,000px.
        val mockView = eligibleView(width = 4000, height = 3000)
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockView, 1f))
            .thenReturn(GlobalBounds(0, 0, 4000, 3000))
        whenever(mockFallbackMapper.map(any(), any())).thenReturn(CapturedViewMapperResult.None)
        val mockRasterizer: ViewRasterizer = mock()
        val testedMapperWithoutTextMasking = CapturedPixelFallbackMapper(
            fallbackMapper = mockFallbackMapper,
            internalLogger = mockInternalLogger,
            viewBoundsResolver = mockViewBoundsResolver,
            viewRasterizer = mockRasterizer
        )

        // When
        val result = testedMapperWithoutTextMasking.map(mockView, mappingContext(ImagePrivacy.MASK_NONE))

        // Then
        assertThat(result).isSameAs(CapturedViewMapperResult.None)
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M delegate to fallback W map { zero width }`(@StringForgery fakeScope: String) {
        // Given
        val mockView = eligibleView(width = 0)
        val mappingContext = mappingContext(ImagePrivacy.MASK_NONE, scope = fakeScope)

        // When
        testedMapper.map(mockView, mappingContext)

        // Then
        verify(mockFallbackMapper).map(mockView, mappingContext)
    }

    @Test
    fun `M delegate to fallback W map { not globally visible }`(@StringForgery fakeScope: String) {
        // Given
        val mockView = eligibleView()
        whenever(mockView.getGlobalVisibleRect(any())).thenReturn(false)
        val mappingContext = mappingContext(ImagePrivacy.MASK_NONE, scope = fakeScope)

        // When
        testedMapper.map(mockView, mappingContext)

        // Then
        verify(mockFallbackMapper).map(mockView, mappingContext)
    }

    @Test
    fun `M emit a placeholder without drawing W map { imagePrivacy is MASK_ALL }`(@StringForgery fakeScope: String) {
        // Given
        val mockView = eligibleView()
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockView, 1f))
            .thenReturn(GlobalBounds(0, 0, 100, 100))
        val mappingContext = mappingContext(ImagePrivacy.MASK_ALL, scope = fakeScope)

        // When
        val result = testedMapper.map(mockView, mappingContext) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes).hasSize(1)
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        // fallbackMapper is consulted first (and here returns None, i.e. no solid background) -
        // only then does the privacy-gated placeholder path apply.
        verify(mockFallbackMapper).map(mockView, mappingContext)
    }

    @Test
    fun `M emit a placeholder without drawing W map { MASK_LARGE_ONLY and large bounds }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val mockView = eligibleView()
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockView, 1f))
            .thenReturn(GlobalBounds(0, 0, 200, 50))
        val mappingContext = mappingContext(ImagePrivacy.MASK_LARGE_ONLY, scope = fakeScope)

        // When
        val result = testedMapper.map(mockView, mappingContext) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        verify(mockFallbackMapper).map(mockView, mappingContext)
    }

    @Test
    fun `M register a pending capture and emit an unresolved pixel W map { MASK_LARGE_ONLY and small bounds }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val mockView = eligibleView()
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockView, 1f))
            .thenReturn(GlobalBounds(0, 0, 50, 50))
        val registered = mutableListOf<PendingPixelCapture>()
        val mappingContext = mappingContext(
            ImagePrivacy.MASK_LARGE_ONLY,
            sink = PendingPixelCaptureSink { registered += it },
            scope = fakeScope
        )

        // When
        val result = testedMapper.map(mockView, mappingContext) as CapturedViewMapperResult.Wireframes

        // Then
        val pixel = result.wireframes.single() as CapturedWireframe.Pixel
        assertThat(pixel.resource).isEqualTo(PixelResource.Unresolved)
        assertThat(registered).hasSize(1)
        assertThat(registered.single().wireframeIdentity).isEqualTo(pixel.identity)
        assertThat(registered.single().ownerIdentity).isEqualTo(mappingContext.ownerIdentity)
        assertThat(registered.single().bitmap).isSameAs(mockBitmap)
        verify(mockFallbackMapper).map(mockView, mappingContext)
    }

    @Test
    fun `M delegate to fallback W map { rasterization fails }`(@StringForgery fakeScope: String) {
        // Given
        val mockView = eligibleView()
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockView, 1f))
            .thenReturn(GlobalBounds(0, 0, 100, 100))
        val testedMapperWithFailingRasterizer = CapturedPixelFallbackMapper(
            fallbackMapper = mockFallbackMapper,
            internalLogger = mockInternalLogger,
            viewBoundsResolver = mockViewBoundsResolver,
            viewRasterizer = ViewRasterizer { null },
            canMaskText = true
        )
        val mappingContext = mappingContext(ImagePrivacy.MASK_NONE, scope = fakeScope)

        // When
        testedMapperWithFailingRasterizer.map(mockView, mappingContext)

        // Then
        verify(mockFallbackMapper).map(mockView, mappingContext)
    }

    @Test
    fun `M register a pending capture and emit an unresolved pixel W map { MASK_NONE }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val mockView = eligibleView()
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockView, 1f))
            .thenReturn(GlobalBounds(0, 0, 100, 100))
        val registered = mutableListOf<PendingPixelCapture>()
        val mappingContext = mappingContext(
            ImagePrivacy.MASK_NONE,
            sink = PendingPixelCaptureSink { registered += it },
            scope = fakeScope
        )

        // When
        val result = testedMapper.map(mockView, mappingContext) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat((result.wireframes.single() as CapturedWireframe.Pixel).resource)
            .isEqualTo(PixelResource.Unresolved)
        assertThat(registered).hasSize(1)
        // A leaf's whole-view rasterization bakes in everything it paints - there's no separate
        // content left for the traversal to visit independently afterward.
        assertThat(result.isTerminal).isTrue()
    }

    @Test
    fun `M rasterize only the background and report non-terminal W map { ViewGroup, children, background }`(
        @StringForgery fakeScope: String,
        @BoolForgery fakeCanMaskText: Boolean
    ) {
        // Given: a themed container (Toolbar, CardView, ...) whose background alone can't reduce
        // to a solid color. Its children must still be captured by their own proper mapper -
        // rasterizing the whole view here would bake them into one opaque bitmap that
        // PixelFallbackSnapshotProcessor's text-detection safety net would then have to
        // blanket-mask, instead of letting a child TextView's real text show through masked (or
        // not) per TextAndInputPrivacy as usual.
        val mockViewGroup: ViewGroup = mock()
        val mockChild: View = mock()
        val mockDrawable: Drawable = mock()
        val mockBackgroundOnlyBitmap: Bitmap = mock()
        whenever(mockViewGroup.width).thenReturn(100)
        whenever(mockViewGroup.height).thenReturn(100)
        whenever(mockViewGroup.background).thenReturn(mockDrawable)
        whenever(mockViewGroup.childCount).thenReturn(1)
        whenever(mockViewGroup.getChildAt(0)).thenReturn(mockChild)
        val resources: Resources = mock()
        val displayMetrics = DisplayMetrics().apply {
            widthPixels = 1000
            heightPixels = 1000
        }
        whenever(mockViewGroup.resources).thenReturn(resources)
        whenever(resources.displayMetrics).thenReturn(displayMetrics)
        whenever(mockViewGroup.getGlobalVisibleRect(any())).thenAnswer { invocation ->
            invocation.getArgument<Rect>(0).set(0, 0, 100, 100)
            true
        }
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockViewGroup, 1f))
            .thenReturn(GlobalBounds(0, 0, 100, 100))
        val registered = mutableListOf<PendingPixelCapture>()
        val testedMapperWithBackgroundRasterizer = CapturedPixelFallbackMapper(
            fallbackMapper = mockFallbackMapper,
            internalLogger = mockInternalLogger,
            viewBoundsResolver = mockViewBoundsResolver,
            viewRasterizer = ViewRasterizer { error("the whole-view rasterizer must not be used here") },
            canMaskText = fakeCanMaskText,
            backgroundRasterizer = ViewBackgroundRasterizer { mockBackgroundOnlyBitmap }
        )
        val mappingContext = mappingContext(
            ImagePrivacy.MASK_NONE,
            sink = PendingPixelCaptureSink { registered += it },
            scope = fakeScope
        )

        // When
        val result = testedMapperWithBackgroundRasterizer.map(mockViewGroup, mappingContext)
            as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.isTerminal).isFalse()
        val pixel = result.wireframes.single() as CapturedWireframe.Pixel
        assertThat(pixel.resource).isEqualTo(PixelResource.Unresolved)
        assertThat(registered).hasSize(1)
        assertThat(registered.single().bitmap).isSameAs(mockBackgroundOnlyBitmap)
        assertThat(registered.single().skipsTextDetection).isEqualTo(!fakeCanMaskText)
    }

    @Test
    fun `M rasterize the whole view and report terminal W map { containers captured, ViewGroup, no children }`(
        @StringForgery fakeScope: String
    ) {
        // Given: a childless ViewGroup has nothing else for the traversal to visit independently
        // afterward, so it keeps the original whole-view rasterization.
        val mockViewGroup: ViewGroup = mock()
        val mockDrawable: Drawable = mock()
        whenever(mockViewGroup.width).thenReturn(100)
        whenever(mockViewGroup.height).thenReturn(100)
        whenever(mockViewGroup.background).thenReturn(mockDrawable)
        whenever(mockViewGroup.childCount).thenReturn(0)
        val resources: Resources = mock()
        val displayMetrics = DisplayMetrics().apply {
            widthPixels = 1000
            heightPixels = 1000
        }
        whenever(mockViewGroup.resources).thenReturn(resources)
        whenever(resources.displayMetrics).thenReturn(displayMetrics)
        whenever(mockViewGroup.getGlobalVisibleRect(any())).thenAnswer { invocation ->
            invocation.getArgument<Rect>(0).set(0, 0, 100, 100)
            true
        }
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockViewGroup, 1f))
            .thenReturn(GlobalBounds(0, 0, 100, 100))
        val registered = mutableListOf<PendingPixelCapture>()
        val mappingContext = mappingContext(
            ImagePrivacy.MASK_NONE,
            sink = PendingPixelCaptureSink { registered += it },
            scope = fakeScope
        )

        // When
        val result = testedContainerMapper.map(mockViewGroup, mappingContext) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.isTerminal).isTrue()
        assertThat(registered.single().bitmap).isSameAs(mockBitmap)
        assertThat(registered.single().skipsTextDetection).isFalse()
    }

    @Test
    fun `M delegate to fallback W map { view area exceeds capturable limit }`(@StringForgery fakeScope: String) {
        // Given: 1000x1000 screen, 8x cap = 8,000,000px - this view is 12,000,000px.
        val mockView = eligibleView(width = 4000, height = 3000)
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockView, 1f))
            .thenReturn(GlobalBounds(0, 0, 4000, 3000))
        val mappingContext = mappingContext(ImagePrivacy.MASK_NONE, scope = fakeScope)

        // When
        testedMapper.map(mockView, mappingContext)

        // Then
        verify(mockFallbackMapper).map(mockView, mappingContext)
    }

    @Test
    fun `M delegate to fallback W map { view is a hardware surface }`(@StringForgery fakeScope: String) {
        // Given
        val mockSurfaceView: SurfaceView = mock()
        whenever(mockSurfaceView.width).thenReturn(100)
        whenever(mockSurfaceView.height).thenReturn(100)
        val resources: Resources = mock()
        val displayMetrics = DisplayMetrics().apply {
            widthPixels = 1000
            heightPixels = 1000
        }
        whenever(mockSurfaceView.resources).thenReturn(resources)
        whenever(resources.displayMetrics).thenReturn(displayMetrics)
        whenever(mockSurfaceView.getGlobalVisibleRect(any())).thenAnswer { invocation ->
            invocation.getArgument<Rect>(0).set(0, 0, 100, 100)
            true
        }
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockSurfaceView, 1f))
            .thenReturn(GlobalBounds(0, 0, 100, 100))
        val mappingContext = mappingContext(ImagePrivacy.MASK_NONE, scope = fakeScope)

        // When
        testedMapper.map(mockSurfaceView, mappingContext)

        // Then
        verify(mockFallbackMapper).map(mockSurfaceView, mappingContext)
    }

    @Test
    fun `M delegate to fallback W map { subtree contains a hardware surface }`(@StringForgery fakeScope: String) {
        // Given
        val mockViewGroup: ViewGroup = mock()
        val mockChildSurfaceView: SurfaceView = mock()
        whenever(mockViewGroup.width).thenReturn(100)
        whenever(mockViewGroup.height).thenReturn(100)
        val resources: Resources = mock()
        val displayMetrics = DisplayMetrics().apply {
            widthPixels = 1000
            heightPixels = 1000
        }
        whenever(mockViewGroup.resources).thenReturn(resources)
        whenever(resources.displayMetrics).thenReturn(displayMetrics)
        whenever(mockViewGroup.getGlobalVisibleRect(any())).thenAnswer { invocation ->
            invocation.getArgument<Rect>(0).set(0, 0, 100, 100)
            true
        }
        whenever(mockViewGroup.childCount).thenReturn(1)
        whenever(mockViewGroup.getChildAt(0)).thenReturn(mockChildSurfaceView)
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockViewGroup, 1f))
            .thenReturn(GlobalBounds(0, 0, 100, 100))
        val mappingContext = mappingContext(ImagePrivacy.MASK_NONE, scope = fakeScope)

        // When
        testedContainerMapper.map(mockViewGroup, mappingContext)

        // Then
        verify(mockFallbackMapper).map(mockViewGroup, mappingContext)
    }
}

private open class CustomRecyclerView(context: Context) : RecyclerView(context)

private open class CustomDrawnView(context: Context) : View(context)

private open class CustomImageView(context: Context) : ImageView(context)

internal enum class EmptyLeafKind {
    PLAIN_VIEW,
    PLAIN_VIEW_TRANSPARENT_BACKGROUND,
    PLAIN_VIEW_FOREGROUND,
    IMAGE_VIEW,
    IMAGE_VIEW_TRANSPARENT_BACKGROUND,
    IMAGE_VIEW_FOREGROUND,
    IMAGE_BUTTON,
    IMAGE_VIEW_SUBCLASS
}

internal enum class PaintingLeafKind {
    VIEW_DRAWABLE_BACKGROUND,
    VIEW_VISIBLE_COLOR_BACKGROUND,
    VIEW_SUBCLASS
}
