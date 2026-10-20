/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.view.ViewStub
import android.webkit.WebView
import android.widget.TextView
import com.datadog.android.api.InternalLogger
import com.datadog.android.heatmaps.heatmapViewKey
import com.datadog.android.internal.heatmaps.HeatmapIdentifierRegistry
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedChild
import com.datadog.android.internal.sessionreplay.composition.CapturedClip
import com.datadog.android.internal.sessionreplay.composition.CapturedModifier
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.R
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.TouchPrivacy
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedEmbeddedContentMapper
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedMapperTypeWrapper
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedMappingContext
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedViewMapper
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedViewMapperRegistry
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedViewMapperResult
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedWebViewMapper
import com.datadog.android.sessionreplay.internal.composition.mapper.ViewRasterizer
import com.datadog.android.sessionreplay.internal.recorder.HeatmapIdentifierResolver
import com.datadog.android.sessionreplay.internal.recorder.ViewUtilsInternal
import com.datadog.android.sessionreplay.recorder.OptionSelectorDetector
import com.datadog.android.sessionreplay.utils.DefaultViewBoundsResolver
import com.datadog.android.sessionreplay.utils.GlobalBounds
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.FloatForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.IdentityHashMap

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class AndroidWindowTraversalTest : AndroidWindowTraversalTestFixture() {

    @Test
    fun `M capture a transformed typed view once W traverseWindow`() {
        // Given
        val stubRoot = mockViewWithDefaults<TextView>(GlobalBounds(0, 0, 100, 50))
        val mockNormalMapper: CapturedViewMapper<View> = mock()

        // When
        val (fakeCopy, fakeWindow) = traverseTransformedRoot(stubRoot, mockNormalMapper)

        // Then
        assertThat(fakeCopy.window.views).hasSize(1)
        assertThat(fakeCopy.window.views.single().isGeometryReliable).isFalse()
        assertThat(fakeCopy.window.views.single().foreground).isNull()
        assertThat(fakeCopy.window.pendingPixelCaptures).hasSize(1)
        val fakeWireframe = fakeWindow.wireframes.single()
        assertThat(fakeWireframe).isInstanceOf(CapturedWireframe.Pixel::class.java)
        assertThat(fakeWireframe.bounds).isEqualTo(fakeWindow.rootLayer.bounds)
        assertThat(fakeWindow.rootLayer.modifiers).containsExactly(CapturedModifier.Opacity(0.5))
        verify(mockNormalMapper, never()).capture(any(), any())
    }

    @Test
    fun `M decline a transformed container W traverseWindow`() {
        // Given
        val stubRoot = mockViewGroup(GlobalBounds(0, 0, 100, 50))
        val stubChild = mockView(GlobalBounds(20, 10, 20, 20))
        whenever(stubChild.parent).thenReturn(stubRoot)
        whenever(stubChild.getTag(R.id.datadog_touch_privacy)).thenReturn(TouchPrivacy.HIDE.name)
        stubRoot.withChildren(stubChild)
        val mockNormalMapper: CapturedViewMapper<View> = mock()

        // When
        val (fakeCopy, fakeWindow) = traverseTransformedRoot(stubRoot, mockNormalMapper)

        // Then
        assertThat(fakeCopy.window.views).hasSize(1)
        assertThat(fakeCopy.window.views.single().isGeometryReliable).isFalse()
        assertThat(fakeCopy.window.views.single().foreground).isNull()
        assertThat(fakeCopy.window.pendingPixelCaptures).isEmpty()
        val fakeWireframe = fakeWindow.wireframes.single()
        assertThat(fakeWireframe).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        assertThat(fakeWireframe.bounds).isEqualTo(fakeWindow.rootLayer.bounds)
        assertThat(fakeWindow.rootLayer.modifiers).containsExactly(CapturedModifier.Opacity(0.5))
        verify(mockNormalMapper, never()).capture(any(), any())
        assertThat(fakeCopy.touchOverrideAreas).containsEntry(Rect(40, 30, 80, 90), TouchPrivacy.HIDE)
    }

    @Test
    fun `M keep the projected clip on a placeholder W traverseWindow {transformed view}`(
        @BoolForgery fakeHidden: Boolean
    ) {
        // When
        val (fakeCopy, fakeWindow) = traverseClippedTransformedView(ViewPixelCapture(mock()), fakeHidden)

        // Then
        val fakeView = fakeCopy.window.views.single()
        assertThat(fakeView.pixelClip).isEqualTo(GlobalBounds(22, 15, 100, 60))
        assertThat(fakeView.explicitClip).isEqualTo(CapturedBounds(11, 7, 50, 31))
        val fakePlaceholder = fakeWindow.wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(fakePlaceholder.clip).isEqualTo(CapturedClip(left = 11, top = 7, right = 39, bottom = 37))
    }

    @Test
    fun `M keep the projected clip on a rasterized view W traverseWindow {transformed view}`() {
        // Given
        val fakePixelCapture = ViewPixelCapture(
            mock(),
            rasterizer = mock<ViewRasterizer>().also {
                whenever(it.rasterize(any(), any(), any())).thenReturn(mock())
            },
            canMaskText = true
        )

        // When
        val (fakeCopy, fakeWindow) = traverseClippedTransformedView(fakePixelCapture, fakeHidden = false)

        // Then
        val fakeView = fakeCopy.window.views.single()
        assertThat(fakeView.pixelClip).isEqualTo(GlobalBounds(22, 15, 100, 60))
        assertThat(fakeView.explicitClip).isEqualTo(CapturedBounds(11, 7, 50, 31))
        val fakePixel = fakeWindow.wireframes.single() as CapturedWireframe.Pixel
        assertThat(fakePixel.clip).isEqualTo(CapturedClip(left = 11, top = 7, right = 39, bottom = 37))
    }

    @Test
    fun `M hide the bounding box W traverseWindow { HIDE override on a rotated view }`() {
        // Given
        val stubRoot = touchOverrideRoot(rotation45(), TouchPrivacy.HIDE)

        // When
        val fakeCopy = traverseRoot(stubRoot)

        // Then
        assertThat(fakeCopy.touchOverrideAreas).isEqualTo(mapOf(Rect(-71, 0, 71, 142) to TouchPrivacy.HIDE))
        assertThat(touchPrivacyReader().read(stubRoot)).isEqualTo(fakeCopy.touchOverrideAreas)
    }

    @Test
    fun `M drop the override W traverseWindow { SHOW override on a rotated view }`() {
        // Given
        val stubRoot = touchOverrideRoot(rotation45(), TouchPrivacy.SHOW)

        // When
        val fakeCopy = traverseRoot(stubRoot)

        // Then
        assertThat(fakeCopy.touchOverrideAreas).isEmpty()
        assertThat(touchPrivacyReader().read(stubRoot)).isEqualTo(fakeCopy.touchOverrideAreas)
    }

    @Test
    fun `M keep the scaled area W traverseWindow { SHOW override on a scaled view }`() {
        // Given
        val stubRoot = touchOverrideRoot(scale2(), TouchPrivacy.SHOW)

        // When
        val fakeCopy = traverseRoot(stubRoot)

        // Then
        assertThat(fakeCopy.touchOverrideAreas).isEqualTo(mapOf(Rect(0, 0, 200, 200) to TouchPrivacy.SHOW))
        assertThat(touchPrivacyReader().read(stubRoot)).isEqualTo(fakeCopy.touchOverrideAreas)
    }

    @Test
    fun `M hide everywhere W traverseWindow { HIDE override on a view whose transform cannot be resolved }`() {
        // Given
        val stubRoot = touchOverrideRoot(unresolvablePerspective(), TouchPrivacy.HIDE)

        // When
        val fakeCopy = traverseRoot(stubRoot)

        // Then
        val fakeEverywhere = Rect(Int.MIN_VALUE, Int.MIN_VALUE, Int.MAX_VALUE, Int.MAX_VALUE)
        assertThat(fakeCopy.touchOverrideAreas).isEqualTo(mapOf(fakeEverywhere to TouchPrivacy.HIDE))
        assertThat(touchPrivacyReader().read(stubRoot)).isEqualTo(fakeCopy.touchOverrideAreas)
    }

    @Test
    fun `M drop the override W traverseWindow { SHOW override on a view whose transform cannot be resolved }`() {
        // Given
        val stubRoot = touchOverrideRoot(unresolvablePerspective(), TouchPrivacy.SHOW)

        // When
        val fakeCopy = traverseRoot(stubRoot)

        // Then
        assertThat(fakeCopy.touchOverrideAreas).isEmpty()
        assertThat(touchPrivacyReader().read(stubRoot)).isEqualTo(fakeCopy.touchOverrideAreas)
    }

    @Test
    fun `M emit a placeholder at the untransformed bounds W traverseWindow { transform cannot be resolved }`() {
        // Given
        val stubRoot = transformedRoot(unresolvablePerspective())
        val mockRasterizer: ViewRasterizer = mock()
        val testedTraversal = traversal(
            pixelCapture = ViewPixelCapture(mock(), rasterizer = mockRasterizer, canMaskText = true),
            rootImagePrivacy = ImagePrivacy.MASK_NONE
        )

        // When
        val fakeCopy = testedTraversal.traverseWindow(
            stubRoot,
            identityFactory.window("window"),
            identityFactory,
            fakeContext
        ) as WindowCopyResult.Present
        val fakeWindow = checkNotNull(CapturedNativeSnapshotBuilder().buildWindow(fakeCopy.window, fakeContext))

        // Then
        val fakePlaceholder = fakeWindow.wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(fakePlaceholder.bounds).isEqualTo(CapturedBounds(0, 0, 100, 100))
        assertThat(fakeCopy.window.pendingPixelCaptures).isEmpty()
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M retain exact pixel geometry W traverseWindow { coordinates exceed float precision }`() {
        // Given
        val fakePixels = GlobalBounds(-2_000_000_123L, 0, 2_000_000_456L, 100)
        val mockRoot = mockView(fakePixels)
        doAnswer { invocation ->
            val fakeLocation = invocation.getArgument<IntArray>(0)
            fakeLocation[0] = fakePixels.x.toInt()
            fakeLocation[1] = fakePixels.y.toInt()
            null
        }.whenever(mockRoot).getLocationOnScreen(any())
        val testedTraversal = AndroidWindowTraversal(
            mapperRegistry = CapturedViewMapperRegistry(emptyList(), noOpFallback, mock()),
            internalLogger = mock(),
            textAndInputPrivacy = TextAndInputPrivacy.MASK_ALL,
            viewIdentifierResolver = mockViewIdentifierResolver,
            drawableToColorMapper = mockDrawableToColorMapper,
            viewUtilsInternal = ViewUtilsInternal()
        )

        // When
        val result = testedTraversal.traverseWindow(
            mockRoot,
            identityFactory.window("window"),
            identityFactory,
            fakeContext
        )

        // Then
        val copiedView = (result as WindowCopyResult.Present).window.views.single()
        assertThat(copiedView.pixelBounds).isEqualTo(fakePixels)
        val normalized = DefaultViewBoundsResolver.resolveViewGlobalBounds(mockRoot, fakeDensity)
        assertThat(copiedView.bounds).isEqualTo(
            CapturedBounds(normalized.x, normalized.y, normalized.width, normalized.height)
        )
    }

    @Test
    fun `M skip reparented child W traverseWindow { distinct parents compare equal }`(
        @Forgery fakeBounds: GlobalBounds
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeBounds)
        val mockFirstChild = mockView(fakeBounds)
        val mockMovedChild = mockView(fakeBounds)
        val fakeOriginalParent = EqualParent()
        val fakeReplacementParent = EqualParent()
        whenever(mockMovedChild.parent).thenReturn(fakeOriginalParent)
        mockRoot.stub {
            on { childCount } doReturn 2
            on { getChildAt(0) } doReturn mockFirstChild
            on { getChildAt(1) } doReturn mockMovedChild
        }
        val fakeReparentingMapper = CapturedViewMapper<View> { view, _ ->
            if (view === mockFirstChild) {
                whenever(mockMovedChild.parent).thenReturn(fakeReplacementParent)
            }
            CapturedViewMapperResult.None
        }

        // When
        val result = traversal(fallback = fakeReparentingMapper).traverseWindow(
            mockRoot,
            identityFactory.window("window"),
            identityFactory,
            fakeContext
        )

        // Then
        assertThat(fakeReplacementParent).isEqualTo(fakeOriginalParent).isNotSameAs(fakeOriginalParent)
        assertThat((result as WindowCopyResult.Present).window.views).hasSize(2)
        verify(mockViewIdentifierResolver, never()).resolveViewId(mockMovedChild)
    }

    @Test
    fun `M drop the child W traverseWindow() { not visible }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakeChildBounds: GlobalBounds
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        val mockHiddenChild = mockView(fakeChildBounds).apply { whenever(isShown).thenReturn(false) }
        whenever(mockRoot.childCount).thenReturn(1)
        whenever(mockRoot.getChildAt(0)).thenReturn(mockHiddenChild)
        val fakeWindowIdentity = identityFactory.window("window")

        // When
        val result = traversal().traverseWindow(mockRoot, fakeWindowIdentity, identityFactory, fakeContext)

        // Then
        val present = result.doneValue() as WindowWalkResult.Present
        assertThat(present.rootLayer.children).isEmpty()
        assertThat(present.layers).hasSize(1)
        assertThat((result.doneValue() as WindowWalkResult.Present).touchOverrideAreas).isEmpty()
    }

    @Test
    fun `M drop the child W traverseWindow() { system noise }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakeChildBounds: GlobalBounds
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        val mockViewStubChild: ViewStub = mockViewWithDefaults(fakeChildBounds)
        whenever(mockRoot.childCount).thenReturn(1)
        whenever(mockRoot.getChildAt(0)).thenReturn(mockViewStubChild)
        val fakeWindowIdentity = identityFactory.window("window")

        // When
        val result = traversal().traverseWindow(mockRoot, fakeWindowIdentity, identityFactory, fakeContext)

        // Then
        val present = result.doneValue() as WindowWalkResult.Present
        assertThat(present.rootLayer.children).isEmpty()
    }

    @Test
    fun `M map the root with the configured privacy W traverseWindow()`(
        @Forgery fakeRootBounds: GlobalBounds,
        forge: Forge
    ) {
        // Given
        val fakeImagePrivacy = forge.aValueFrom(ImagePrivacy::class.java, exclude = listOf(ImagePrivacy.MASK_ALL))
        val fakeTextPrivacy = forge.aValueFrom(
            TextAndInputPrivacy::class.java,
            exclude = listOf(TextAndInputPrivacy.MASK_ALL)
        )
        val mockRoot = mockView(fakeRootBounds)
        val fakeContexts = IdentityHashMap<View, CapturedMappingContext>()

        // When
        traversal(
            fallback = recordingMapper(fakeContexts),
            rootImagePrivacy = fakeImagePrivacy,
            textAndInputPrivacy = fakeTextPrivacy
        ).traverseWindow(mockRoot, identityFactory.window("window"), identityFactory, fakeContext)

        // Then
        val fakeRootContext = checkNotNull(fakeContexts[mockRoot])
        assertThat(fakeRootContext.imagePrivacy).isEqualTo(fakeImagePrivacy)
        assertThat(fakeRootContext.textAndInputPrivacy).isEqualTo(fakeTextPrivacy)
    }

    @Test
    fun `M capture the foreground with the pixel capture W traverseWindow() {foreground drawable}`(
        @Forgery fakeRootBounds: GlobalBounds
    ) {
        // Given
        val stubForeground: Drawable = mock()
        val stubRoot = mockViewWithDefaults<View>(fakeRootBounds) { on { foreground } doReturn stubForeground }
        val mockPixelCapture: ViewPixelCapture = mock()

        // When
        traversal(pixelCapture = mockPixelCapture, rootImagePrivacy = ImagePrivacy.MASK_NONE)
            .traverseWindow(stubRoot, identityFactory.window("window"), identityFactory, fakeContext)

        // Then
        verify(mockPixelCapture).captureDecoration(eq(stubRoot), eq(stubForeground), any(), any(), any())
    }

    @Test
    fun `M capture the foreground with the pixel capture W traverseWindow() {WebView foreground drawable}`(
        @Forgery fakeBounds: GlobalBounds
    ) {
        // Given
        val stubForeground: Drawable = mock()
        val stubWebView: WebView = mockViewWithDefaults(fakeBounds) { on { foreground } doReturn stubForeground }
        val mockRoot = mockViewGroup(fakeBounds)
        mockRoot.withChildren(stubWebView)
        val mockPixelCapture: ViewPixelCapture = mock()

        // When
        traversal(
            typedMappers = listOf(
                CapturedMapperTypeWrapper(
                    WebView::class.java,
                    CapturedWebViewMapper(mockViewIdentifierResolver, mockViewBoundsResolver)
                )
            ),
            pixelCapture = mockPixelCapture,
            rootImagePrivacy = ImagePrivacy.MASK_NONE
        ).traverseWindow(mockRoot, identityFactory.window("window"), identityFactory, fakeContext)

        // Then
        verify(mockPixelCapture).captureDecoration(eq(stubWebView), eq(stubForeground), any(), any(), any())
    }

    @Test
    fun `M apply a tagged override to the whole subtree W traverseWindow()`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakeGroupBounds: GlobalBounds,
        @Forgery fakeGrandChildBounds: GlobalBounds
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        val mockGroup = mockViewGroup(fakeGroupBounds)
        val mockGrandChild = mockView(fakeGrandChildBounds)
        whenever(mockGroup.getTag(R.id.datadog_image_privacy)).thenReturn(ImagePrivacy.MASK_NONE.toString())
        whenever(mockGroup.getTag(R.id.datadog_text_and_input_privacy))
            .thenReturn(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS.toString())
        mockGroup.withChildren(mockGrandChild)
        mockRoot.withChildren(mockGroup)
        val fakeContexts = IdentityHashMap<View, CapturedMappingContext>()

        // When
        traversal(fallback = recordingMapper(fakeContexts), rootImagePrivacy = ImagePrivacy.MASK_ALL)
            .traverseWindow(mockRoot, identityFactory.window("window"), identityFactory, fakeContext)

        // Then
        val fakeRootContext = checkNotNull(fakeContexts[mockRoot])
        assertThat(fakeRootContext.imagePrivacy).isEqualTo(ImagePrivacy.MASK_ALL)
        assertThat(fakeRootContext.textAndInputPrivacy).isEqualTo(TextAndInputPrivacy.MASK_ALL)
        listOf(mockGroup, mockGrandChild).forEach { view ->
            val fakeViewContext = checkNotNull(fakeContexts[view])
            assertThat(fakeViewContext.imagePrivacy).isEqualTo(ImagePrivacy.MASK_NONE)
            assertThat(fakeViewContext.textAndInputPrivacy).isEqualTo(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS)
        }
    }

    @Test
    fun `M prefer the nearest tagged override W traverseWindow() { nested overrides }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakeGroupBounds: GlobalBounds,
        @Forgery fakeChildBounds: GlobalBounds,
        @Forgery fakeSiblingBounds: GlobalBounds
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        val mockGroup = mockViewGroup(fakeGroupBounds)
        val mockChild = mockView(fakeChildBounds)
        val mockSibling = mockView(fakeSiblingBounds)
        whenever(mockGroup.getTag(R.id.datadog_image_privacy)).thenReturn(ImagePrivacy.MASK_NONE.toString())
        whenever(mockChild.getTag(R.id.datadog_image_privacy)).thenReturn(ImagePrivacy.MASK_LARGE_ONLY.toString())
        mockGroup.withChildren(mockChild)
        mockRoot.withChildren(mockGroup, mockSibling)
        val fakeContexts = IdentityHashMap<View, CapturedMappingContext>()

        // When
        traversal(fallback = recordingMapper(fakeContexts), rootImagePrivacy = ImagePrivacy.MASK_ALL)
            .traverseWindow(mockRoot, identityFactory.window("window"), identityFactory, fakeContext)

        // Then
        assertThat(checkNotNull(fakeContexts[mockGroup]).imagePrivacy).isEqualTo(ImagePrivacy.MASK_NONE)
        assertThat(checkNotNull(fakeContexts[mockChild]).imagePrivacy).isEqualTo(ImagePrivacy.MASK_LARGE_ONLY)
        assertThat(checkNotNull(fakeContexts[mockSibling]).imagePrivacy).isEqualTo(ImagePrivacy.MASK_ALL)
    }

    @Test
    fun `M mark every descendant of an option selector W traverseWindow()`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakeSelectorBounds: GlobalBounds,
        @Forgery fakeRowBounds: GlobalBounds,
        @Forgery fakeOptionBounds: GlobalBounds,
        @Forgery fakeSiblingBounds: GlobalBounds
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        val mockSelector = mockViewGroup(fakeSelectorBounds)
        val mockRow = mockViewGroup(fakeRowBounds)
        val mockOption = mockView(fakeOptionBounds)
        val mockSibling = mockView(fakeSiblingBounds)
        mockRow.withChildren(mockOption)
        mockSelector.withChildren(mockRow)
        mockRoot.withChildren(mockSelector, mockSibling)
        val stubOptionSelectorDetector: OptionSelectorDetector = mock {
            on { isOptionSelector(mockSelector) } doReturn true
        }
        val fakeContexts = IdentityHashMap<View, CapturedMappingContext>()

        // When
        traversal(fallback = recordingMapper(fakeContexts), optionSelectorDetector = stubOptionSelectorDetector)
            .traverseWindow(mockRoot, identityFactory.window("window"), identityFactory, fakeContext)

        // Then
        listOf(mockRoot, mockSelector, mockSibling).forEach { view ->
            assertThat(checkNotNull(fakeContexts[view]).hasOptionSelectorParent).isFalse()
        }
        listOf(mockRow, mockOption).forEach { view ->
            assertThat(checkNotNull(fakeContexts[view]).hasOptionSelectorParent).isTrue()
        }
    }

    @Test
    fun `M not recurse into native children W traverseWindow() { fallback mapper returns a pixel wireframe }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakePixelGroupBounds: GlobalBounds,
        @Forgery fakeGrandChildBounds: GlobalBounds
    ) {
        // Given: [View.draw] already bakes the grandchild into the bitmap this mapper rasterized -
        // walking it again as a separate native child would only double-describe it.
        val mockRoot = mockViewGroup(fakeRootBounds)
        val mockPixelGroup = mockViewGroup(fakePixelGroupBounds)
        val mockGrandChild = mockView(fakeGrandChildBounds)
        mockPixelGroup.withChildren(mockGrandChild)
        mockRoot.withChildren(mockPixelGroup)
        val fakePixelMapper = CapturedViewMapper<View> { view, mappingContext ->
            if (view === mockPixelGroup) {
                CapturedViewMapperResult.Wireframes(
                    listOf(
                        CapturedWireframe.Pixel(
                            identity = mappingContext.identityFactory.imageWireframe(mappingContext.ownerIdentity),
                            bounds = CapturedBounds(0, 0, 10, 10),
                            resource = PixelResource.Unresolved
                        )
                    )
                )
            } else {
                CapturedViewMapperResult.None
            }
        }
        val fakeWindowIdentity = identityFactory.window("window")

        // When
        val result = traversal(fallback = fakePixelMapper)
            .traverseWindow(mockRoot, fakeWindowIdentity, identityFactory, fakeContext)

        // Then
        val present = result.doneValue() as WindowWalkResult.Present
        val pixelGroupLayer = present.layers.first { it.identity != present.rootLayer.identity }
        assertThat(pixelGroupLayer.children).hasSize(1) // the pixel wireframe only, no native child layer
        assertThat(present.wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
        // No layer was created for the grandchild since a terminal pixel wireframe skips recursion.
        assertThat(present.layers).hasSize(2) // root + pixel group only
    }

    @Test
    fun `M keep descendant touch overrides W traverseWindow() { fallback mapper returns a pixel wireframe }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakePixelGroupBounds: GlobalBounds,
        @Forgery fakeGrandChildBounds: GlobalBounds
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        val mockPixelGroup = mockViewGroup(fakePixelGroupBounds)
        val mockGrandChild = mockView(fakeGrandChildBounds)
        whenever(mockGrandChild.getTag(R.id.datadog_touch_privacy)).thenReturn(TouchPrivacy.HIDE.name)
        mockPixelGroup.withChildren(mockGrandChild)
        mockRoot.withChildren(mockPixelGroup)
        val stubPixelMapper = CapturedViewMapper<View> { view, mappingContext ->
            if (view === mockPixelGroup) {
                CapturedViewMapperResult.Wireframes(
                    listOf(
                        CapturedWireframe.Pixel(
                            identity = mappingContext.identityFactory.imageWireframe(mappingContext.ownerIdentity),
                            bounds = CapturedBounds(0, 0, 10, 10),
                            resource = PixelResource.Unresolved
                        )
                    )
                )
            } else {
                CapturedViewMapperResult.None
            }
        }

        // When
        val result = traversal(fallback = stubPixelMapper)
            .traverseWindow(mockRoot, identityFactory.window("window"), identityFactory, fakeContext)

        // Then
        val present = result.doneValue() as WindowWalkResult.Present
        assertThat(present.layers).hasSize(2)
        assertThat(present.touchOverrideAreas).containsValue(TouchPrivacy.HIDE)
    }

    @Test
    fun `M emit a placeholder and not recurse W traverseWindow() { hidden tag }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakeHiddenBounds: GlobalBounds,
        @Forgery fakeGrandChildBounds: GlobalBounds
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        val mockHiddenGroup = mockViewGroup(fakeHiddenBounds)
        val mockGrandChild = mockView(fakeGrandChildBounds)
        mockHiddenGroup.stub {
            on { getTag(any()) } doReturn true
            on { childCount } doReturn 1
            on { getChildAt(0) } doReturn mockGrandChild
        }
        mockRoot.withChildren(mockHiddenGroup)
        val fakeWindowIdentity = identityFactory.window("window")

        // When
        val result = traversal().traverseWindow(mockRoot, fakeWindowIdentity, identityFactory, fakeContext)

        // Then
        val present = result.doneValue() as WindowWalkResult.Present
        val hiddenLayer = present.layers.first { it.identity != present.rootLayer.identity }
        assertThat(hiddenLayer.children).hasSize(1)
        val placeholder = present.wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(placeholder.label).isEqualTo("Hidden")
        assertThat(present.layers).hasSize(2)
    }

    @Test
    fun `M stop at WebView slot and continue siblings W traverseWindow() { WebView has native descendants }`(
        @Forgery fakeBounds: GlobalBounds
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeBounds)
        val mockWebView: WebView = mockViewWithDefaults(fakeBounds)
        val mockImplementationChild = mockViewGroup(fakeBounds)
        val mockImplementationGrandchild = mockView(fakeBounds)
        mockWebView.withChildren(mockImplementationChild)
        mockImplementationChild.withChildren(mockImplementationGrandchild)
        val mockSibling = mockViewGroup(fakeBounds)
        val mockSiblingChild = mockView(fakeBounds)
        mockSibling.withChildren(mockSiblingChild)
        mockRoot.withChildren(mockWebView, mockSibling)
        val mockSlotId = mockViewIdentifierResolver.resolveViewId(mockWebView)
        val testedTraversal = webViewTraversal(fallback = markerMapper)

        // When
        val present = testedTraversal.traverseWindow(
            mockRoot,
            identityFactory.window("window"),
            identityFactory,
            fakeContext
        ).doneValue() as WindowWalkResult.Present

        // Then
        val slot = present.wireframes.filterIsInstance<CapturedWireframe.WebView>().single()
        assertThat(slot.identity.wireId).isEqualTo(mockSlotId)
        assertThat(present.layers).hasSize(4)
        assertThat(present.wireframes).hasSize(4)
        val webViewLayer = present.layers.single { it.identity.localId == mockSlotId.toString() }
        assertThat(webViewLayer.children).containsExactly(CapturedChild.Wireframe(slot.identity))
        verify(mockWebView, never()).getChildAt(any())
        verify(mockViewIdentifierResolver, never()).resolveViewId(mockImplementationChild)
        verify(mockViewIdentifierResolver, never()).resolveViewId(mockImplementationGrandchild)
        verify(mockViewIdentifierResolver).resolveViewId(mockSiblingChild)
    }

    @Test
    fun `M hide WebView before mapping slot W traverseWindow() { WebView has hidden tag and native child }`(
        @Forgery fakeBounds: GlobalBounds
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeBounds)
        val mockWebView: WebView = mockViewWithDefaults(fakeBounds)
        whenever(mockWebView.getTag(R.id.datadog_hidden)).thenReturn(true)
        val mockImplementationChild = mockView(fakeBounds)
        mockWebView.withChildren(mockImplementationChild)
        mockRoot.withChildren(mockWebView)
        val testedTraversal = webViewTraversal()

        // When
        val present = testedTraversal.traverseWindow(
            mockRoot,
            identityFactory.window("window"),
            identityFactory,
            fakeContext
        ).doneValue() as WindowWalkResult.Present

        // Then
        assertThat(present.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        assertThat(present.layers).hasSize(2)
        verify(mockWebView, never()).getChildAt(any())
        verify(mockViewIdentifierResolver, never()).resolveViewId(mockImplementationChild)
    }

    @Test
    fun `M traverse mapped container children W traverseWindow() { dedicated mapper only describes own view }`(
        @Forgery fakeBounds: GlobalBounds
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeBounds)
        val mockChild = mockViewGroup(fakeBounds)
        val mockGrandchild = mockView(fakeBounds)
        mockRoot.withChildren(mockChild)
        mockChild.withChildren(mockGrandchild)
        val testedTraversal = traversal(
            fallback = markerMapper,
            typedMappers = listOf(
                CapturedMapperTypeWrapper(
                    ViewGroup::class.java,
                    CapturedViewMapper<ViewGroup> { view, context -> markerMapper.map(view, context) }
                )
            )
        )

        // When
        val present = testedTraversal.traverseWindow(
            mockRoot,
            identityFactory.window("window"),
            identityFactory,
            fakeContext
        ).doneValue() as WindowWalkResult.Present

        // Then
        assertThat(present.layers).hasSize(3)
        assertThat(present.wireframes).hasSize(3)
        verify(mockViewIdentifierResolver).resolveViewId(mockGrandchild)
    }

    @Test
    fun `M preserve child order W traverseWindow() { multiple children }`(forge: Forge) {
        // Given
        val mockRoot = mockViewGroup(forge.getForgery<GlobalBounds>())
        val fakeChildren = List(3) { mockView(forge.getForgery<GlobalBounds>()) }
        whenever(mockRoot.childCount).thenReturn(fakeChildren.size)
        fakeChildren.forEachIndexed { index, child -> whenever(mockRoot.getChildAt(index)).thenReturn(child) }
        val fakeWindowIdentity = identityFactory.window("window")

        // When
        val result = traversal().traverseWindow(mockRoot, fakeWindowIdentity, identityFactory, fakeContext)

        // Then
        val present = result.doneValue() as WindowWalkResult.Present
        val childIdentities = present.rootLayer.children.map { it.identity }
        val expectedOrder = fakeChildren.map { child ->
            present.layers.first { layer ->
                layer.identity.localId == mockViewIdentifierResolver.resolveViewId(child).toString()
            }.identity
        }
        assertThat(childIdentities).isEqualTo(expectedOrder)
    }

    @Test
    fun `M compute clip against ancestor bounds W traverseWindow() { child overflows parent }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @LongForgery(min = 1L, max = 500L) fakeRightOverflow: Long,
        @LongForgery(min = 1L, max = 500L) fakeBottomOverflow: Long
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        val fakeChildBounds = GlobalBounds(
            x = fakeRootBounds.x,
            y = fakeRootBounds.y,
            width = fakeRootBounds.width + fakeRightOverflow,
            height = fakeRootBounds.height + fakeBottomOverflow
        )
        val mockChild = mockView(fakeChildBounds)
        whenever(mockRoot.childCount).thenReturn(1)
        whenever(mockRoot.getChildAt(0)).thenReturn(mockChild)
        val fakeWindowIdentity = identityFactory.window("window")

        // When
        val result = traversal(
            fallback = markerMapper
        ).traverseWindow(mockRoot, fakeWindowIdentity, identityFactory, fakeContext)

        // Then
        val present = result.doneValue() as WindowWalkResult.Present
        val childWireframe = present.wireframes.first {
            it.bounds.x == fakeChildBounds.x &&
                it.bounds.width == fakeChildBounds.width
        }
        assertThat(childWireframe.clip).isEqualTo(
            CapturedClip(top = null, bottom = fakeBottomOverflow, left = null, right = fakeRightOverflow)
        )
    }

    // region resolveNativeClipModifier
    //
    // resolveNativeClipModifier is a plain top-level function taking a raw Float? radius - no
    // mocking, no fakes, no traverseWindow()-level integration needed. The only part of native clip
    // support that isn't unit-tested is nativeOutlineRadiusPx's own few lines of real
    // Outline/ViewOutlineProvider interop, which unitTests.isReturnDefaultValues=true makes
    // impossible to observe meaningfully in this environment regardless of how it's structured -
    // see that function's own doc.

    @Test
    fun `M emit a Clip modifier W resolveNativeClipModifier { radius is positive }`(
        @LongForgery(min = 200L, max = 2000L) fakeWidth: Long,
        @LongForgery(min = 200L, max = 2000L) fakeHeight: Long,
        @FloatForgery(min = 1f, max = 50f) fakeRadiusPx: Float,
        @FloatForgery(min = 0.75f, max = 4f) fakeDensity: Float
    ) {
        // Given: width/height stay well above any possible radius/density value here (max 50px /
        // min 0.75 density =~ 66.7, vs. a 100+ half-side floor), so the clamp never engages and the
        // expected radius stays a simple radiusPx/density conversion.
        val bounds = CapturedBounds(0, 0, fakeWidth, fakeHeight)

        // When
        val clip = resolveNativeClipModifier(fakeRadiusPx, bounds, fakeDensity)

        // Then
        val expectedRadius = (fakeRadiusPx / fakeDensity).toDouble()
        assertThat(clip?.path).isEqualTo(
            "M $expectedRadius,0 " +
                "L ${fakeWidth - expectedRadius},0 A $expectedRadius,$expectedRadius 0 0 1 " +
                "$fakeWidth.0,$expectedRadius " +
                "L $fakeWidth.0,${fakeHeight - expectedRadius} A $expectedRadius,$expectedRadius 0 0 1 " +
                "${fakeWidth - expectedRadius},$fakeHeight.0 " +
                "L $expectedRadius,$fakeHeight.0 A $expectedRadius,$expectedRadius 0 0 1 " +
                "0,${fakeHeight - expectedRadius} " +
                "L 0,$expectedRadius A $expectedRadius,$expectedRadius 0 0 1 $expectedRadius,0 Z"
        )
    }

    @Test
    fun `M return null W resolveNativeClipModifier { radius is null }`(
        @Forgery fakeChildBounds: GlobalBounds,
        @FloatForgery(min = 0.75f, max = 4f) fakeDensity: Float
    ) {
        assertThat(resolveNativeClipModifier(null, fakeChildBounds.toCaptured(), fakeDensity)).isNull()
    }

    @Test
    fun `M return null W resolveNativeClipModifier { radius resolves to zero }`(
        @Forgery fakeChildBounds: GlobalBounds,
        @FloatForgery(min = 0.75f, max = 4f) fakeDensity: Float
    ) {
        // Given: a plain rectangular outline has no visual effect the existing per-wireframe
        // ancestor-bounds crop doesn't already provide.
        assertThat(resolveNativeClipModifier(0f, fakeChildBounds.toCaptured(), fakeDensity)).isNull()
    }
    // endregion

    // region embedded content mapper priority

    @Test
    fun `M emit the embedded content wireframe W visit { view is slot-tagged }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakeChildBounds: GlobalBounds,
        @StringForgery fakeSlotId: String
    ) {
        // Given
        val root = mockViewGroup(fakeRootBounds)
        val child = mockView(fakeChildBounds)
        whenever(root.childCount).thenReturn(1)
        whenever(root.getChildAt(0)).thenReturn(child)
        val windowIdentity = identityFactory.window("window")
        val mockEmbeddedContentMapper: CapturedEmbeddedContentMapper = mock()
        whenever(mockEmbeddedContentMapper.hasSlotId(child)).thenReturn(true)
        whenever(mockEmbeddedContentMapper.map(eq(child), any())).thenAnswer { invocation ->
            val ctx = invocation.getArgument<CapturedMappingContext>(1)
            CapturedViewMapperResult.Wireframes(
                listOf(
                    CapturedWireframe.EmbeddedContent(
                        identity = ctx.identityFactory.embeddedContentWireframe(ctx.ownerIdentity),
                        bounds = CapturedBounds(0, 0, 100, 50),
                        slotId = fakeSlotId,
                        isVisible = true
                    )
                ),
                isTerminal = true
            )
        }

        // When
        val result = traversal(
            fallback = markerMapper,
            embeddedContentMapper = mockEmbeddedContentMapper
        ).traverseWindow(root, windowIdentity, identityFactory, fakeContext).doneValue()

        // Then: the embedded content mapper's own wireframe is emitted instead of markerMapper's -
        // slot tagging takes priority over the type-based registry/fallback.
        val present = result as WindowWalkResult.Present
        val embedded = present.wireframes.filterIsInstance<CapturedWireframe.EmbeddedContent>().single()
        assertThat(embedded.slotId).isEqualTo(fakeSlotId)
    }

    @Test
    fun `M not emit the embedded content wireframe W visit { view is privacy-hidden and slot-tagged }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakeChildBounds: GlobalBounds
    ) {
        // Given: privacy masking always wins over slot tagging - a privacy-hidden view is never
        // exposed via an embedded content placeholder either.
        val root = mockViewGroup(fakeRootBounds)
        val child = mockView(fakeChildBounds)
        whenever(child.getTag(R.id.datadog_hidden)).thenReturn(true)
        whenever(root.childCount).thenReturn(1)
        whenever(root.getChildAt(0)).thenReturn(child)
        val windowIdentity = identityFactory.window("window")
        val mockEmbeddedContentMapper: CapturedEmbeddedContentMapper = mock()
        whenever(mockEmbeddedContentMapper.hasSlotId(child)).thenReturn(true)

        // When
        val result = traversal(
            fallback = markerMapper,
            embeddedContentMapper = mockEmbeddedContentMapper
        ).traverseWindow(root, windowIdentity, identityFactory, fakeContext).doneValue()

        // Then
        val present = result as WindowWalkResult.Present
        assertThat(present.wireframes.filterIsInstance<CapturedWireframe.EmbeddedContent>()).isEmpty()
        verify(mockEmbeddedContentMapper, never()).map(eq(child), any())
    }
    // endregion

    @Test
    fun `M emit a Shadow modifier W visit { view has positive elevation }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakeChildBounds: GlobalBounds
    ) {
        // Given: elevationPx is chosen relative to the test's own (randomized) fakeDensity so it
        // always converts to exactly 4dp, rounding to the Material elevation table's 4dp row -
        // (offsetY=2, blur=4) for the key/umbra layer.
        val root = mockViewGroup(fakeRootBounds)
        val child = mockView(fakeChildBounds)
        whenever(child.elevation).thenReturn(4f * fakeDensity)
        whenever(root.childCount).thenReturn(1)
        whenever(root.getChildAt(0)).thenReturn(child)
        val windowIdentity = identityFactory.window("window")

        // When
        val result = traversal(
            fallback = markerMapper
        ).traverseWindow(root, windowIdentity, identityFactory, fakeContext).doneValue()

        // Then
        val present = result as WindowWalkResult.Present
        val childLayer = present.layers.first {
            it.identity.localId == mockViewIdentifierResolver.resolveViewId(child).toString()
        }
        val shadow = childLayer.modifiers.filterIsInstance<CapturedModifier.Shadow>().single()
        assertThat(shadow.offsetX).isEqualTo(0.0)
        assertThat(shadow.offsetY).isEqualTo(2.0)
        assertThat(shadow.radius).isEqualTo(4.0)
    }

    @Test
    fun `M not emit a Shadow modifier W visit { view has zero elevation and translationZ }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakeChildBounds: GlobalBounds
    ) {
        // Given: a flat view (no Z) casts no shadow.
        val root = mockViewGroup(fakeRootBounds)
        val child = mockView(fakeChildBounds)
        whenever(root.childCount).thenReturn(1)
        whenever(root.getChildAt(0)).thenReturn(child)
        val windowIdentity = identityFactory.window("window")

        // When
        val result = traversal(
            fallback = markerMapper
        ).traverseWindow(root, windowIdentity, identityFactory, fakeContext).doneValue()

        // Then
        val present = result as WindowWalkResult.Present
        val childLayer = present.layers.first {
            it.identity.localId == mockViewIdentifierResolver.resolveViewId(child).toString()
        }
        assertThat(childLayer.modifiers.filterIsInstance<CapturedModifier.Shadow>()).isEmpty()
    }

    @Test
    fun `M abort the whole capture W traverseWindow() { deadline expires mid walk }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @LongForgery(min = 1L, max = 1000L) fakeDeadlineNs: Long
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        val fakeChildren = List(5) { mockView(fakeRootBounds) }
        whenever(mockRoot.childCount).thenReturn(fakeChildren.size)
        fakeChildren.forEachIndexed { index, child -> whenever(mockRoot.getChildAt(index)).thenReturn(child) }
        val fakeWindowIdentity = identityFactory.window("window")
        var fakeCalls = 0
        val fakeExpiringContext = CaptureGenerationContext(
            id = 1L,
            startedAtNs = 0L,
            deadlineNs = fakeDeadlineNs,
            timeProvider = CaptureTimeProvider {
                fakeCalls++
                if (fakeCalls <= 2) 0L else fakeDeadlineNs * 2
            }
        )
        val testedTraversal = AndroidWindowTraversal(
            mapperRegistry = CapturedViewMapperRegistry(emptyList(), noOpFallback, mock()),
            internalLogger = mock(),
            textAndInputPrivacy = TextAndInputPrivacy.MASK_ALL,
            viewIdentifierResolver = mockViewIdentifierResolver,
            viewBoundsResolver = mockViewBoundsResolver,
            viewUtilsInternal = ViewUtilsInternal()
        )

        // When
        val result = testedTraversal.traverseWindow(mockRoot, fakeWindowIdentity, identityFactory, fakeExpiringContext)

        // Then
        assertThat(result.doneValue()).isEqualTo(WindowWalkResult.Aborted)
    }

    @Test
    fun `M retain local mapper clip W traverseWindow { ancestor clip does not restrict drawing }`() {
        // Given
        val mockRoot = mockViewGroup(GlobalBounds(0, 0, 100, 100))
        val fakeMapper = CapturedViewMapper<View> { _, context ->
            CapturedViewMapperResult.Wireframes(
                CapturedWireframe.Shape(
                    context.identityFactory.shapeWireframe(context.ownerIdentity),
                    CapturedBounds(0, 0, 100, 100),
                    clip = CapturedClip(left = 20)
                )
            )
        }

        // When
        val result = traversal(fallback = fakeMapper).traverseWindow(
            mockRoot,
            identityFactory.window("window"),
            identityFactory,
            fakeContext
        ).doneValue() as WindowWalkResult.Present

        // Then
        assertThat(result.wireframes.single().clip).isEqualTo(CapturedClip(left = 20))
    }

    @Test
    fun `M intersect local mapper clip with ancestor clip W traverseWindow`() {
        // Given
        val mockRoot = mockViewGroup(GlobalBounds(0, 0, 100, 100))
        val fakeMapper = CapturedViewMapper<View> { _, context ->
            CapturedViewMapperResult.Wireframes(
                CapturedWireframe.Shape(
                    context.identityFactory.shapeWireframe(context.ownerIdentity),
                    CapturedBounds(-10, -20, 130, 150),
                    clip = CapturedClip(top = 5, bottom = 40, left = 25, right = 5)
                )
            )
        }

        // When
        val result = traversal(fallback = fakeMapper).traverseWindow(
            mockRoot,
            identityFactory.window("window"),
            identityFactory,
            fakeContext
        ).doneValue() as WindowWalkResult.Present

        // Then
        assertThat(
            result.wireframes.single().clip
        ).isEqualTo(CapturedClip(top = 20, bottom = 40, left = 25, right = 20))
    }

    @Test
    fun `M add a touch override area W traverseWindow() { view tagged with touch privacy }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakeChildBounds: GlobalBounds,
        @IntForgery(min = 0, max = 1000) fakeLocationX: Int,
        @IntForgery(min = 0, max = 1000) fakeLocationY: Int
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        val mockChild = mockView(fakeChildBounds)
        whenever(mockChild.getTag(R.id.datadog_touch_privacy)).thenReturn(TouchPrivacy.HIDE.name)
        whenever(mockChild.getLocationOnScreen(any())).thenAnswer {
            val fakeLocation = it.getArgument<IntArray>(0)
            fakeLocation[0] = fakeLocationX
            fakeLocation[1] = fakeLocationY
            null
        }
        whenever(mockRoot.childCount).thenReturn(1)
        whenever(mockRoot.getChildAt(0)).thenReturn(mockChild)
        val fakeWindowIdentity = identityFactory.window("window")

        // When
        val result = traversal().traverseWindow(mockRoot, fakeWindowIdentity, identityFactory, fakeContext)

        // Then
        val expectedArea = Rect(
            fakeLocationX,
            fakeLocationY,
            fakeLocationX + mockChild.width,
            fakeLocationY + mockChild.height
        )
        assertThat((result.doneValue() as WindowWalkResult.Present).touchOverrideAreas)
            .containsEntry(expectedArea, TouchPrivacy.HIDE)
    }

    @Test
    fun `M not add a touch override area W traverseWindow() { view has no touch privacy tag }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakeChildBounds: GlobalBounds
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        val mockChild = mockView(fakeChildBounds)
        whenever(mockRoot.childCount).thenReturn(1)
        whenever(mockRoot.getChildAt(0)).thenReturn(mockChild)
        val fakeWindowIdentity = identityFactory.window("window")

        // When
        val result = traversal().traverseWindow(mockRoot, fakeWindowIdentity, identityFactory, fakeContext)

        // Then
        assertThat((result.doneValue() as WindowWalkResult.Present).touchOverrideAreas).isEmpty()
    }

    @Test
    fun `M log an error and not add an area W traverseWindow() { invalid touch privacy tag }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakeChildBounds: GlobalBounds,
        @StringForgery fakeInvalidValue: String
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        val mockChild = mockView(fakeChildBounds)
        whenever(mockChild.getTag(R.id.datadog_touch_privacy)).thenReturn(fakeInvalidValue)
        whenever(mockRoot.childCount).thenReturn(1)
        whenever(mockRoot.getChildAt(0)).thenReturn(mockChild)
        val fakeWindowIdentity = identityFactory.window("window")
        val mockInternalLogger: InternalLogger = mock()
        val testedTraversal = AndroidWindowTraversal(
            mapperRegistry = CapturedViewMapperRegistry(emptyList(), noOpFallback, mock()),
            internalLogger = mockInternalLogger,
            textAndInputPrivacy = TextAndInputPrivacy.MASK_ALL,
            viewIdentifierResolver = mockViewIdentifierResolver,
            viewBoundsResolver = mockViewBoundsResolver,
            viewUtilsInternal = ViewUtilsInternal()
        )

        // When
        val result = testedTraversal.traverseWindow(mockRoot, fakeWindowIdentity, identityFactory, fakeContext)

        // Then
        assertThat((result.doneValue() as WindowWalkResult.Present).touchOverrideAreas).isEmpty()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            "Invalid privacy level",
            throwableClass = IllegalArgumentException::class.java
        )
    }

    @Test
    fun `M retain occluded touch overrides W traverseWindow() { opaque sibling covers view }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakeChildBounds: GlobalBounds,
        @IntForgery(min = 0, max = 1000) fakeLocationX: Int,
        @IntForgery(min = 0, max = 1000) fakeLocationY: Int
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        val mockVictim = mockView(fakeChildBounds)
        whenever(mockVictim.getTag(R.id.datadog_touch_privacy)).thenReturn(TouchPrivacy.HIDE.name)
        whenever(mockVictim.getLocationOnScreen(any())).thenAnswer {
            val fakeLocation = it.getArgument<IntArray>(0)
            fakeLocation[0] = fakeLocationX
            fakeLocation[1] = fakeLocationY
            null
        }
        val mockCoveringView = mockOpaqueCoveringView(fakeChildBounds)
        mockRoot.stub {
            on { childCount } doReturn 2
            on { getChildAt(0) } doReturn mockVictim
            on { getChildAt(1) } doReturn mockCoveringView
        }
        val fakeWindowIdentity = identityFactory.window("window")

        // When
        val result = traversal(fallback = markerMapper)
            .traverseWindow(mockRoot, fakeWindowIdentity, identityFactory, fakeContext)

        // Then
        val present = result.doneValue() as WindowWalkResult.Present
        assertThat(present.wireframes).hasSize(2)
        val expectedArea = Rect(
            fakeLocationX,
            fakeLocationY,
            fakeLocationX + mockVictim.width,
            fakeLocationY + mockVictim.height
        )
        assertThat((result.doneValue() as WindowWalkResult.Present).touchOverrideAreas)
            .containsEntry(expectedArea, TouchPrivacy.HIDE)
    }

    @Test
    fun `M still map both children W traverseWindow() { later sibling only partially overlaps }`(
        @Forgery fakeRootBounds: GlobalBounds
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        val fakeVictimBounds = GlobalBounds(x = 0L, y = 0L, width = 100L, height = 100L)
        val fakePartialCoverBounds = GlobalBounds(x = 0L, y = 0L, width = 50L, height = 50L)
        val mockVictim = mockView(fakeVictimBounds)
        val mockPartialCover = mockOpaqueCoveringView(fakePartialCoverBounds)
        mockRoot.stub {
            on { childCount } doReturn 2
            on { getChildAt(0) } doReturn mockVictim
            on { getChildAt(1) } doReturn mockPartialCover
        }
        val fakeWindowIdentity = identityFactory.window("window")

        // When
        val result = traversal(fallback = markerMapper)
            .traverseWindow(mockRoot, fakeWindowIdentity, identityFactory, fakeContext)

        // Then
        val present = result.doneValue() as WindowWalkResult.Present
        assertThat(present.wireframes).hasSize(3)
    }

    @Test
    fun `M still map both children W traverseWindow() { later sibling fully overlaps but is translucent }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakeChildBounds: GlobalBounds
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        val mockVictim = mockView(fakeChildBounds)
        val mockTranslucentCover = mockOpaqueCoveringView(fakeChildBounds).apply {
            whenever(alpha).thenReturn(0.5f)
        }
        mockRoot.stub {
            on { childCount } doReturn 2
            on { getChildAt(0) } doReturn mockVictim
            on { getChildAt(1) } doReturn mockTranslucentCover
        }
        val fakeWindowIdentity = identityFactory.window("window")

        // When
        val result = traversal(fallback = markerMapper)
            .traverseWindow(mockRoot, fakeWindowIdentity, identityFactory, fakeContext)

        // Then
        val present = result.doneValue() as WindowWalkResult.Present
        assertThat(present.wireframes).hasSize(3)
    }

    // A 2x3 scale gives a 200x150 px box at density 2, and the 50x20 px clip lands at (22, 15) px, 100x60 px.
    private fun traverseClippedTransformedView(
        pixelCapture: ViewPixelCapture,
        fakeHidden: Boolean
    ): Pair<WindowCopyResult.Present, CapturedWindow> {
        fakeDensity = 2f
        val stubRoot = mockViewWithDefaults<TextView>(GlobalBounds(0, 0, 100, 50))
        val stubMatrix: Matrix = mock()
        whenever(stubMatrix.getValues(any())).thenAnswer {
            floatArrayOf(2f, 0f, 0f, 0f, 3f, 0f, 0f, 0f, 1f).copyInto(it.getArgument(0))
            null
        }
        whenever(stubRoot.matrix).thenReturn(stubMatrix)
        whenever(stubRoot.clipBounds).thenReturn(Rect(11, 5, 61, 25))
        if (fakeHidden) whenever(stubRoot.getTag(R.id.datadog_hidden)).thenReturn(true)

        val fakeCopy = traversal(pixelCapture = pixelCapture, rootImagePrivacy = ImagePrivacy.MASK_NONE)
            .traverseWindow(stubRoot, identityFactory.window("window"), identityFactory, fakeContext) as
            WindowCopyResult.Present
        return fakeCopy to checkNotNull(CapturedNativeSnapshotBuilder().buildWindow(fakeCopy.window, fakeContext))
    }

    private fun traverseTransformedRoot(
        stubRoot: View,
        mockNormalMapper: CapturedViewMapper<View>
    ): Pair<WindowCopyResult.Present, CapturedWindow> {
        val stubMatrix: Matrix = mock()
        whenever(stubMatrix.getValues(any())).thenAnswer {
            floatArrayOf(2f, 0f, 0f, 0f, 3f, 0f, 0f, 0f, 1f).copyInto(it.getArgument(0))
            null
        }
        whenever(stubRoot.matrix).thenReturn(stubMatrix)
        whenever(stubRoot.alpha).thenReturn(0.5f)
        whenever(stubRoot.foreground).thenReturn(mock<ColorDrawable>())
        val testedTraversal = traversal(
            fallback = mockNormalMapper,
            typedMappers = listOf(CapturedMapperTypeWrapper(View::class.java, mockNormalMapper)),
            pixelCapture = ViewPixelCapture(
                mock(),
                rasterizer = mock<ViewRasterizer>().also {
                    whenever(it.rasterize(any(), any(), any())).thenReturn(mock())
                },
                canMaskText = true
            ),
            rootImagePrivacy = ImagePrivacy.MASK_NONE
        )
        val fakeCopy = testedTraversal.traverseWindow(
            stubRoot,
            identityFactory.window("window"),
            identityFactory,
            fakeContext
        ) as WindowCopyResult.Present
        return fakeCopy to checkNotNull(CapturedNativeSnapshotBuilder().buildWindow(fakeCopy.window, fakeContext))
    }

    private fun transformedRoot(fakeMatrix: FloatArray): View {
        val stubRoot = mockView(GlobalBounds(0, 0, 100, 100))
        val stubMatrix: Matrix = mock()
        whenever(stubMatrix.getValues(any())).thenAnswer {
            fakeMatrix.copyInto(it.getArgument(0))
            null
        }
        whenever(stubRoot.matrix).thenReturn(stubMatrix)
        return stubRoot
    }

    private fun touchOverrideRoot(fakeMatrix: FloatArray, fakePrivacy: TouchPrivacy): View =
        transformedRoot(fakeMatrix).also {
            whenever(it.getTag(R.id.datadog_touch_privacy)).thenReturn(fakePrivacy.name)
        }

    private fun traverseRoot(stubRoot: View): WindowCopyResult.Present = traversal().traverseWindow(
        stubRoot,
        identityFactory.window("window"),
        identityFactory,
        fakeContext
    ) as WindowCopyResult.Present

    private fun touchPrivacyReader() = WindowTouchPrivacyReader(
        timeProvider = CaptureTimeProvider { 0L },
        isMainThreadWindow = { true }
    )

    private fun rotation45() = floatArrayOf(0.70710677f, -0.70710677f, 0f, 0.70710677f, 0.70710677f, 0f, 0f, 0f, 1f)

    private fun scale2() = floatArrayOf(2f, 0f, 0f, 0f, 2f, 0f, 0f, 0f, 1f)

    // A view this wide crosses the camera plane, so its corners cannot be bounded.
    private fun unresolvablePerspective() = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, -0.02f, 0f, 1f)

    private fun webViewTraversal(fallback: CapturedViewMapper<View> = noOpFallback) = traversal(
        fallback = fallback,
        typedMappers = listOf(
            CapturedMapperTypeWrapper(
                WebView::class.java,
                CapturedWebViewMapper(mockViewIdentifierResolver, mockViewBoundsResolver)
            )
        )
    )

    /** A view whose bounds fully cover whatever it's stacked on top of, painted with opaque black. */
    @Suppress("DEPRECATION")
    private fun mockOpaqueCoveringView(bounds: GlobalBounds): View {
        val mockDrawable: ColorDrawable = mock { on { opacity } doReturn PixelFormat.OPAQUE }
        whenever(mockDrawableToColorMapper.mapDrawableToColor(eq(mockDrawable), any())).thenReturn(Color.BLACK)
        return mockViewWithDefaults(bounds) {
            on { alpha } doReturn 1f
            on { background } doReturn mockDrawable
        }
    }

    private fun recordingMapper(contexts: MutableMap<View, CapturedMappingContext>) =
        CapturedViewMapper<View> { view, mappingContext ->
            contexts[view] = mappingContext
            CapturedViewMapperResult.None
        }

    private class EqualParent : ViewParent by mock<ViewParent>() {
        override fun equals(other: Any?): Boolean = other is EqualParent

        override fun hashCode(): Int = 0
    }

    @Test
    fun `M attach a permanentId W traverseWindow() { heatmap resolver configured, view is a valid tap target }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @StringForgery fakeViewUrl: String
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        stubTapTarget(mockRoot)
        val fakeRegistry = HeatmapIdentifierRegistry.create()
        val fakeResolver = heatmapResolver(fakeRegistry)

        // When
        val result = traversal(fallback = markerMapper, heatmapResolver = fakeResolver)
            .traverseWindow(mockRoot, identityFactory.window("window"), identityFactory, fakeContext, fakeViewUrl)
            .doneValue()

        // Then
        val present = result as WindowWalkResult.Present
        val wireframe = present.wireframes.single()
        assertThat(wireframe.permanentId).isNotNull()
        assertThat(fakeRegistry.getHeatmapIdentifier(heatmapViewKey(mockRoot), fakeViewUrl)?.rawValue)
            .isEqualTo(wireframe.permanentId)
    }

    @Test
    fun `M not attach a permanentId W traverseWindow() { no heatmap resolver configured }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @StringForgery fakeViewUrl: String
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        stubTapTarget(mockRoot)

        // When
        val result = traversal(fallback = markerMapper)
            .traverseWindow(mockRoot, identityFactory.window("window"), identityFactory, fakeContext, fakeViewUrl)
            .doneValue()

        // Then
        val present = result as WindowWalkResult.Present
        assertThat(present.wireframes.single().permanentId).isNull()
    }

    @Test
    fun `M not attach a permanentId W traverseWindow() { heatmap resolver configured but no viewUrl }`(
        @Forgery fakeRootBounds: GlobalBounds
    ) {
        // Given
        val mockRoot = mockViewGroup(fakeRootBounds)
        stubTapTarget(mockRoot)

        // When
        val result = traversal(fallback = markerMapper, heatmapResolver = heatmapResolver())
            .traverseWindow(mockRoot, identityFactory.window("window"), identityFactory, fakeContext)
            .doneValue()

        // Then
        val present = result as WindowWalkResult.Present
        assertThat(present.wireframes.single().permanentId).isNull()
    }

    @Test
    fun `M not attach a permanentId W traverseWindow() { view is not a valid tap target }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakeLeafBounds: GlobalBounds,
        @StringForgery fakeViewUrl: String
    ) {
        // Given: a leaf View that is neither clickable nor a container needing a path for children.
        val mockRoot = mockViewGroup(fakeRootBounds)
        stubTapTarget(mockRoot)
        val mockLeaf = mockView(fakeLeafBounds)
        mockRoot.withChildren(mockLeaf)

        // When
        val result = traversal(fallback = markerMapper, heatmapResolver = heatmapResolver())
            .traverseWindow(mockRoot, identityFactory.window("window"), identityFactory, fakeContext, fakeViewUrl)
            .doneValue()

        // Then
        val present = result as WindowWalkResult.Present
        val leafWireframe = present.wireframes.first { it.bounds.x == fakeLeafBounds.x }
        assertThat(leafWireframe.permanentId).isNull()
    }

    @Test
    fun `M not attach a permanentId W traverseWindow() { native View reached through a Compose interop handoff }`(
        @Forgery fakeRootBounds: GlobalBounds,
        @Forgery fakeHostBounds: GlobalBounds,
        @Forgery fakeInteropBounds: GlobalBounds,
        @StringForgery fakeViewUrl: String
    ) {
        // Given: heatmaps for Compose-embedded native content are explicitly out of scope for now.
        val mockRoot = mockViewGroup(fakeRootBounds)
        val mockComposeHost = mockView(fakeHostBounds)
        val mockInteropView = mockView(fakeInteropBounds)
        stubTapTarget(mockInteropView)
        mockRoot.withChildren(mockComposeHost)
        val mockDecomposer: CompositionHostDecomposer = mock()
        whenever(mockDecomposer.canDecompose(mockComposeHost)).thenReturn(true)
        whenever(mockDecomposer.decompose(eq(mockComposeHost), any())).thenAnswer {
            val request = it.getArgument<CompositionHostDecomposeRequest>(1)
            val fakeChildIdentity = request.identityFactory.composeNode(request.hostIdentity, "interop")
            if (request.nativeViewHandoff(
                    mockInteropView,
                    fakeChildIdentity,
                    request.imagePrivacy,
                    request.textAndInputPrivacy
                )
            ) {
                CompositionHostDecomposeResult(
                    listOf(CapturedChild.Layer(fakeChildIdentity)),
                    emptyList(),
                    emptyList(),
                    emptyMap()
                )
            } else {
                null
            }
        }

        // When
        val result = traversal(
            fallback = markerMapper,
            compositionHostDecomposer = mockDecomposer,
            heatmapResolver = heatmapResolver()
        ).traverseWindow(mockRoot, identityFactory.window("window"), identityFactory, fakeContext, fakeViewUrl)
            .doneValue()

        // Then
        val present = result as WindowWalkResult.Present
        val interopWireframe = present.wireframes.first { it.bounds.x == fakeInteropBounds.x }
        assertThat(interopWireframe.permanentId).isNull()
    }

    private fun stubTapTarget(view: View) {
        whenever(view.isClickable).thenReturn(true)
        whenever(view.visibility).thenReturn(View.VISIBLE)
    }

    private fun heatmapResolver(
        registry: HeatmapIdentifierRegistry = HeatmapIdentifierRegistry.create()
    ) = HeatmapIdentifierResolver(appPackageName = "com.example.app", registry = registry, internalLogger = mock())
}
