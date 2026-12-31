/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.AccessibilityAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedModifier
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.sessionreplay.IMAGE_DIMEN_CONSIDERED_PII_IN_DP
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.compose.internal.utils.ComposeWindowOffset
import com.datadog.android.sessionreplay.compose.test.elmyr.SessionReplayComposeForgeConfigurator
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCapture
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCaptureSink
import com.datadog.android.sessionreplay.utils.GlobalBounds
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.lang.reflect.InvocationTargetException
import androidx.compose.ui.geometry.Rect as ComposeRect
import org.mockito.Mockito.mock as mockJavaClass

@Extensions(ExtendWith(MockitoExtension::class), ExtendWith(ForgeExtension::class))
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(SessionReplayComposeForgeConfigurator::class)
internal class GranularComposePixelCaptureTest : GranularComposeTestFixture() {
    private val fakeRasterizer = FakeComposeHostCaptureRasterizer()
    private val testedPixelDecomposer = pixelDecomposer(fakeRasterizer)

    @ParameterizedTest
    @CsvSource("MASK_ALL,MASK_NONE", "MASK_LARGE_ONLY,MASK_NONE", "MASK_LARGE_ONLY,MASK_LARGE_ONLY")
    fun `M protect nonsemantic paint W decompose() { masked ancestor }`(
        fakeParentPrivacy: ImagePrivacy,
        fakeChildPrivacy: ImagePrivacy
    ) {
        // Given
        whenever(mockHost.width).thenReturn(512)
        whenever(mockHost.height).thenReturn(512)
        val fakeLogo = node(bounds = GlobalBounds(20, 20, 20, 20), boundsInRoot = ComposeRect(40f, 40f, 80f, 80f))
        whenever(mockSemanticsUtils.getImagePrivacyOverride(fakeLogo)).thenReturn(fakeChildPrivacy)
        val fakeParent = node(
            listOf(fakeLogo),
            bounds = GlobalBounds(0, 0, 200, 200),
            boundsInRoot = ComposeRect(0f, 0f, 400f, 400f)
        )
        whenever(mockSemanticsUtils.getImagePrivacyOverride(fakeParent)).thenReturn(fakeParentPrivacy)
        val fakeCanvas = node(
            bounds = GlobalBounds(0, 0, 200, 200),
            boundsInRoot = ComposeRect(0f, 0f, 400f, 400f)
        )
        installModifier(fakeCanvas, Modifier.drawBehind {})
        stubLayoutChildren(fakeParent) { listOf(fakeCanvas.layoutInfo, fakeLogo.layoutInfo) }
        scene(fakeParent)

        // When
        val result = testedPixelDecomposer.decompose(mockHost, imagePrivacyRequest())

        // Then
        assertThat(fakeRasterizer.callCount).isZero()
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Pixel>()).isEmpty()
    }

    @Test
    fun `M protect unclassified ancestor paint W decompose()`(@Mock mockImage: ImageBitmap) {
        // Given
        whenever(mockHost.width).thenReturn(512)
        whenever(mockHost.height).thenReturn(512)
        val fakeLogo = node()
        whenever(mockSemanticsUtils.getImagePrivacyOverride(fakeLogo)).thenReturn(ImagePrivacy.MASK_NONE)
        val fakeParent = node(listOf(fakeLogo))
        whenever(mockSemanticsUtils.getImagePrivacyOverride(fakeParent)).thenReturn(ImagePrivacy.MASK_ALL)
        whenever(mockImage.width).thenReturn(240)
        whenever(mockImage.height).thenReturn(240)
        installModifier(fakeParent, Modifier.paint(BitmapPainter(mockImage)))
        scene(fakeParent)

        // When
        val result = testedPixelDecomposer.decompose(mockHost, imagePrivacyRequest())

        // Then
        assertThat(fakeRasterizer.callCount).isZero()
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Pixel>()).isEmpty()
    }

    @Test
    fun `M fail closed W decompose() { layout children unavailable }`(@Mock mockLayout: LayoutInfo) {
        // Given
        val fakeLogo = node()
        whenever(mockSemanticsUtils.getImagePrivacyOverride(fakeLogo)).thenReturn(ImagePrivacy.MASK_NONE)
        val fakeParent = node(listOf(fakeLogo))
        whenever(mockSemanticsUtils.getImagePrivacyOverride(fakeParent)).thenReturn(ImagePrivacy.MASK_ALL)
        whenever(mockLayout.isAttached).thenReturn(true)
        whenever(mockLayout.isPlaced).thenReturn(true)
        whenever(mockLayout.getModifierInfo()).thenReturn(emptyList())
        whenever(fakeParent.layoutInfo).thenReturn(mockLayout)
        scene(fakeParent)

        // When
        val result = testedPixelDecomposer.decompose(mockHost, imagePrivacyRequest())

        // Then
        assertThat(result).isNotNull()
        assertThat(fakeRasterizer.callCount).isZero()
        assertThat(fakeIsIncompatible.get()).isFalse()
    }

    @Test
    fun `M retain disjoint pixels W decompose() { small text has unclassified modifiers }`() {
        // Given
        val fakeText = node(bounds = GlobalBounds(0, 0, 20, 20), boundsInRoot = ComposeRect(0f, 0f, 40f, 40f))
        text(fakeText, forge.anAlphabeticalString())
        installModifier(fakeText, Modifier.graphicsLayer())
        scene(fakeText, node(boundsInRoot = ComposeRect(80f, 0f, 120f, 40f)))

        // When
        val result = testedPixelDecomposer.decompose(mockHost, largeImageRequest())

        // Then
        val captured = checkNotNull(result)
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Text>()).hasSize(1)
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Pixel>()).hasSize(1)
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
    }

    @Test
    fun `M stop layout inspection and allow a fresh capture W decompose() { deadline expires }`() {
        // Given
        val fakeLeaf = node()
        whenever(mockSemanticsUtils.getImagePrivacyOverride(fakeLeaf)).thenReturn(ImagePrivacy.MASK_NONE)
        val fakeInner = node(listOf(fakeLeaf))
        val fakeOuter = node(listOf(fakeInner))
        val fakeRoot = scene(fakeLeaf)
        whenever(mockSemanticsUtils.getImagePrivacyOverride(fakeRoot)).thenReturn(ImagePrivacy.MASK_ALL)
        stubLayoutChildren(fakeRoot) { listOf(fakeOuter.layoutInfo) }
        var fakeActive = true
        var fakeExpire = true
        stubLayoutChildren(fakeOuter) {
            if (fakeExpire) fakeActive = false
            listOf(fakeInner.layoutInfo)
        }

        // When
        val expired = testedPixelDecomposer.decompose(mockHost, imagePrivacyRequest { fakeActive })

        // Then
        assertThat(expired).isNull()
        assertThat(fakeRasterizer.callCount).isZero()
        verify(fakeInner.layoutInfo, never()).getModifierInfo()

        // When
        fakeExpire = false
        fakeActive = true
        val fresh = testedPixelDecomposer.decompose(mockHost, imagePrivacyRequest { fakeActive })

        // Then
        assertThat(checkNotNull(fresh).wireframes.filterIsInstance<CapturedWireframe.Pixel>()).hasSize(1)
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
    }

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
        // Empty structural children do not leave unused fallback layers.
        assertThat(captured.nodes).hasSize(1)
    }

    @ParameterizedTest
    @EnumSource(ImagePrivacy::class)
    fun `M emit no wireframe W decompose() { tagged paint-free Spacer }`(fakePrivacy: ImagePrivacy) {
        // Given
        val fakeWidthDp = forge.anInt(min = 10, max = 200)
        val fakeHeightDp = forge.anInt(min = 10, max = 200)
        val fakePlaceholderLabel = forge.anAlphabeticalString()
        val fakeSpacer = node(
            bounds = GlobalBounds(0, 0, fakeWidthDp.toLong(), fakeHeightDp.toLong()),
            boundsInRoot = ComposeRect(0f, 0f, fakeWidthDp * 2f, fakeHeightDp * 2f)
        )
        installModifier(fakeSpacer, Modifier.size(fakeWidthDp.dp).testTag(forge.anAlphabeticalString()))
        scene(fakeSpacer)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = fakePrivacy,
                pixelCapturePlaceholderLabelFor = { _, privacy ->
                    fakePlaceholderLabel.takeIf { privacy != ImagePrivacy.MASK_NONE }
                }
            )
        )

        // Then
        assertThat(checkNotNull(result).wireframes).isEmpty()
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @Test
    fun `M still queue pixel capture W decompose() { tagged childless leaf with unknown modifier }`() {
        // Given
        val fakeSizeDp = forge.anInt(min = 10, max = 80)
        val fakeUnknownModifier = object : Modifier.Element {}
        val fakeLeaf = node(
            bounds = GlobalBounds(0, 0, fakeSizeDp.toLong(), fakeSizeDp.toLong()),
            boundsInRoot = ComposeRect(0f, 0f, fakeSizeDp * 2f, fakeSizeDp * 2f)
        )
        installModifier(
            fakeLeaf,
            Modifier.size(fakeSizeDp.dp).testTag(forge.anAlphabeticalString()).then(fakeUnknownModifier)
        )
        scene(fakeLeaf)

        // When
        val result = testedPixelDecomposer.decompose(mockHost, request())

        // Then
        assertThat(checkNotNull(result).wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
    }

    @Test
    fun `M still queue pixel capture W decompose() { tagged childless leaf with custom drawing }`() {
        // Given
        val fakeSizeDp = forge.anInt(min = 10, max = 80)
        val fakeLeaf = node(
            bounds = GlobalBounds(0, 0, fakeSizeDp.toLong(), fakeSizeDp.toLong()),
            boundsInRoot = ComposeRect(0f, 0f, fakeSizeDp * 2f, fakeSizeDp * 2f)
        )
        installModifier(fakeLeaf, Modifier.size(fakeSizeDp.dp).testTag(forge.anAlphabeticalString()).drawBehind {})
        scene(fakeLeaf)

        // When
        val result = testedPixelDecomposer.decompose(mockHost, request())

        // Then
        assertThat(checkNotNull(result).wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
    }

    @Test
    fun `M still queue pixel capture W decompose() { tagged leaf with nonsemantic layout child }`(
        @Mock mockLayoutChild: LayoutInfo
    ) {
        // Given
        val fakeSizeDp = forge.anInt(min = 10, max = 80)
        val fakeLeaf = node(
            bounds = GlobalBounds(0, 0, fakeSizeDp.toLong(), fakeSizeDp.toLong()),
            boundsInRoot = ComposeRect(0f, 0f, fakeSizeDp * 2f, fakeSizeDp * 2f)
        )
        installModifier(fakeLeaf, Modifier.size(fakeSizeDp.dp).testTag(forge.anAlphabeticalString()))
        stubLayoutChildren(fakeLeaf) { listOf(mockLayoutChild) }
        scene(fakeLeaf)

        // When
        val result = testedPixelDecomposer.decompose(mockHost, request())

        // Then
        assertThat(checkNotNull(result).wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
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
        scene(node(), node(boundsInRoot = ComposeRect(100f, 100f, 140f, 140f)))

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
    fun `M abort before drawing W decompose() { overlap filtering consumes deadline }`(@Mock mockBounds: ComposeRect) {
        // Given
        var fakeActive = true
        whenever(mockBounds.left).thenReturn(100f)
        whenever(mockBounds.top).thenReturn(0f)
        whenever(mockBounds.right).thenReturn(140f)
        whenever(mockBounds.bottom).thenReturn(40f)
        whenever(mockBounds.width).thenReturn(40f)
        whenever(mockBounds.height).thenReturn(40f)
        whenever(mockBounds.overlaps(any())).thenAnswer {
            fakeActive = false
            false
        }
        scene(node(boundsInRoot = ComposeRect(0f, 0f, 40f, 40f)), node(boundsInRoot = mockBounds))

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(shouldContinue = { fakeActive })
        )

        // Then
        assertThat(result).isNull()
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @Test
    fun `M discard expired raster and allow fresh capture W decompose() { draw consumes deadline }`(
        @Mock mockBitmap: Bitmap
    ) {
        // Given
        scene(node())
        whenever(mockBitmap.width).thenReturn(30)
        whenever(mockBitmap.height).thenReturn(40)
        var fakeActive = true
        var fakeExpireOnDraw = true
        val testedDecomposer = pixelDecomposer(
            FakeComposeHostCaptureRasterizer { regions ->
                fakeActive = !fakeExpireOnDraw
                regions.map { mockBitmap }
            }
        )
        val fakeRegistered = mutableListOf<PendingPixelCapture>()
        val fakeSink = PendingPixelCaptureSink { fakeRegistered += it }

        // When
        val expired = testedDecomposer.decompose(
            mockHost,
            request(shouldContinue = { fakeActive }, pendingPixelCaptureSink = fakeSink)
        )

        // Then
        assertThat(expired).isNull()
        assertThat(fakeRegistered).isEmpty()

        // When
        fakeActive = true
        fakeExpireOnDraw = false
        val fresh = testedDecomposer.decompose(
            mockHost,
            request(shouldContinue = { fakeActive }, pendingPixelCaptureSink = fakeSink)
        )

        // Then
        assertThat(fresh).isNotNull()
        assertThat(fakeRegistered).hasSize(1)
        assertThat(fakeIsIncompatible.get()).isFalse()
    }

    @Test
    fun `M walk the children instead of capturing W decompose() { drawing-effect node holds a restricted node }`() {
        // Given
        val fakeRestricted = restrictedNode(forge.aValueFrom(RestrictedKind::class.java))
        scene(drawingEffectNode(child = fakeRestricted))

        // When
        val result = testedPixelDecomposer.decompose(mockHost, request())

        // Then
        val captured = checkNotNull(result)
        assertThat(fakeRasterizer.callCount).isEqualTo(0)
        assertThat(captured.wireframes).noneMatch { it is CapturedWireframe.Pixel }
    }

    @Test
    fun `M emit a placeholder without drawing W decompose() { capture overlaps a restricted node }`() {
        // Given
        val fakeCandidate = node(boundsInRoot = ComposeRect(0f, 0f, 100f, 100f))
        val fakeRestricted = restrictedNode(
            forge.aValueFrom(RestrictedKind::class.java),
            boundsInRoot = ComposeRect(50f, 50f, 150f, 150f)
        )
        scene(fakeCandidate, fakeRestricted)

        // When
        val result = testedPixelDecomposer.decompose(mockHost, request())

        // Then
        val captured = checkNotNull(result)
        assertThat(fakeRasterizer.callCount).isEqualTo(0)
        assertThat(captured.wireframes).noneMatch { it is CapturedWireframe.Pixel }
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.PrivacyPlaceholder>())
            .anyMatch { it.label == CAPTURE_UNAVAILABLE_LABEL }
    }

    @Test
    fun `M reject host pixels W decompose() { protected drawing may overflow its bounds }`() {
        // Given
        val fakeCandidate = node(boundsInRoot = ComposeRect(0f, 0f, 100f, 100f))
        val fakeRestricted = restrictedNode(
            forge.aValueFrom(RestrictedKind::class.java),
            boundsInRoot = ComposeRect(200f, 200f, 300f, 300f)
        )
        scene(fakeCandidate, fakeRestricted)

        // When
        val result = testedPixelDecomposer.decompose(mockHost, request())

        // Then
        val captured = checkNotNull(result)
        assertThat(fakeRasterizer.callCount).isZero()
        assertThat(fakeRasterizer.lastRegions).isEmpty()
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Pixel>()).isEmpty()
    }

    @Test
    fun `M judge a capture by the nearest image privacy override W decompose() { override on an ancestor }`() {
        // Given
        val fakeHostPrivacy = forge.aValueFrom(ImagePrivacy::class.java)
        val fakeOverride = forge.aValueFrom(ImagePrivacy::class.java, exclude = listOf(fakeHostPrivacy))
        val fakeContainer = node(children = listOf(node()))
        whenever(mockSemanticsUtils.getImagePrivacyOverride(fakeContainer)).thenReturn(fakeOverride)
        scene(fakeContainer)
        val fakeJudgedPrivacies = mutableListOf<ImagePrivacy>()

        // When
        testedPixelDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = fakeHostPrivacy,
                pixelCapturePlaceholderLabelFor = { _, privacy ->
                    fakeJudgedPrivacies += privacy
                    null
                }
            )
        )

        // Then
        assertThat(fakeJudgedPrivacies).containsExactly(fakeOverride)
    }

    @Test
    fun `M walk the children W decompose() { drawing-effect node holds another image override }`() {
        // Given
        val fakeHostPrivacy = forge.aValueFrom(ImagePrivacy::class.java)
        val fakeOverride = forge.aValueFrom(ImagePrivacy::class.java, exclude = listOf(fakeHostPrivacy))
        val fakeChild = node()
        whenever(mockSemanticsUtils.getImagePrivacyOverride(fakeChild)).thenReturn(fakeOverride)
        scene(drawingEffectNode(child = fakeChild))
        val fakeJudgedPrivacies = mutableListOf<ImagePrivacy>()

        // When
        testedPixelDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = fakeHostPrivacy,
                pixelCapturePlaceholderLabelFor = { _, privacy ->
                    fakeJudgedPrivacies += privacy
                    null
                }
            )
        )

        // Then
        assertThat(fakeJudgedPrivacies).containsOnly(fakeHostPrivacy, fakeOverride)
    }

    @Test
    fun `M emit a placeholder without drawing W decompose() { capture overlaps a stricter image override }`(
        @StringForgery fakeLabel: String
    ) {
        // Given
        val fakeCandidate = node(boundsInRoot = ComposeRect(0f, 0f, 100f, 100f))
        val fakeStricter = node(boundsInRoot = ComposeRect(50f, 50f, 150f, 150f))
        whenever(mockSemanticsUtils.getImagePrivacyOverride(fakeStricter)).thenReturn(ImagePrivacy.MASK_ALL)
        scene(fakeCandidate, fakeStricter)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = ImagePrivacy.MASK_NONE,
                pixelCapturePlaceholderLabelFor = { _, privacy ->
                    fakeLabel.takeIf { privacy == ImagePrivacy.MASK_ALL }
                }
            )
        )

        // Then
        val captured = checkNotNull(result)
        assertThat(fakeRasterizer.callCount).isEqualTo(0)
        assertThat(captured.wireframes).noneMatch { it is CapturedWireframe.Pixel }
    }

    @Test
    fun `M reject foreign crops W decompose() { stricter scope has drawing outside the semantics tree }`(
        @BoolForgery fakeCandidateFirst: Boolean
    ) {
        // Given
        val fakeText = node(boundsInRoot = ComposeRect(0f, 0f, 20f, 20f))
        text(fakeText, forge.anAlphabeticalString())
        val fakeScope = node(listOf(fakeText), boundsInRoot = ComposeRect(0f, 0f, 40f, 40f))
        whenever(mockSemanticsUtils.getImagePrivacyOverride(fakeScope)).thenReturn(ImagePrivacy.MASK_ALL)
        val fakeCandidate = node(boundsInRoot = ComposeRect(80f, 0f, 120f, 40f))
        // A nonsemantic Canvas can paint here without appearing among fakeScope's semantic children.
        if (fakeCandidateFirst) scene(fakeCandidate, fakeScope) else scene(fakeScope, fakeCandidate)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(pixelCapturePlaceholderLabelFor = { _, privacy ->
                "Image".takeIf { privacy == ImagePrivacy.MASK_ALL }
            })
        )

        // Then
        val captured = checkNotNull(result)
        assertThat(fakeRasterizer.callCount).isZero()
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Pixel>()).isEmpty()
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Text>()).hasSize(1)
    }

    @Test
    fun `M reject foreign crops W decompose() { stricter policy is inherited from the host }`(
        @BoolForgery fakeCandidateFirst: Boolean
    ) {
        // Given
        whenever(mockHost.width).thenReturn(512)
        whenever(mockHost.height).thenReturn(512)
        val fakeText = node(bounds = GlobalBounds(0, 0, 10, 10), boundsInRoot = ComposeRect(0f, 0f, 20f, 20f))
        text(fakeText, forge.anAlphabeticalString())
        val fakeScope = node(
            listOf(fakeText),
            GlobalBounds(0, 0, 20, 20),
            boundsInRoot = ComposeRect(0f, 0f, 40f, 40f)
        )
        val fakeCandidate = node(
            bounds = GlobalBounds(40, 0, 20, 20),
            boundsInRoot = ComposeRect(80f, 0f, 120f, 40f)
        )
        whenever(mockSemanticsUtils.getImagePrivacyOverride(fakeCandidate)).thenReturn(ImagePrivacy.MASK_NONE)
        if (fakeCandidateFirst) scene(fakeCandidate, fakeScope) else scene(fakeScope, fakeCandidate)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = ImagePrivacy.MASK_ALL,
                hostBounds = CapturedBounds(0, 0, 256, 256),
                pixelCapturePlaceholderLabelFor = { _, privacy -> "Image".takeIf { privacy == ImagePrivacy.MASK_ALL } }
            )
        )

        // Then
        val captured = checkNotNull(result)
        assertThat(fakeRasterizer.callCount).isZero()
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Pixel>()).isEmpty()
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Text>()).hasSize(1)
    }

    @Test
    fun `M retain the nearest image override W decompose() { host policy is inherited }`(
        @BoolForgery fakeNonsemanticWrapper: Boolean
    ) {
        // Given
        whenever(mockHost.width).thenReturn(512)
        whenever(mockHost.height).thenReturn(512)
        val fakeLeaf = node(bounds = GlobalBounds(10, 10, 20, 20), boundsInRoot = ComposeRect(20f, 20f, 60f, 60f))
        whenever(mockSemanticsUtils.getImagePrivacyOverride(fakeLeaf)).thenReturn(ImagePrivacy.MASK_NONE)
        val fakeParent =
            node(listOf(fakeLeaf), GlobalBounds(0, 0, 100, 100), boundsInRoot = ComposeRect(0f, 0f, 200f, 200f))
        if (fakeNonsemanticWrapper) {
            val fakeWrapper = node(listOf(fakeLeaf))
            stubLayoutChildren(fakeParent) { listOf(fakeWrapper.layoutInfo) }
        }
        scene(fakeParent)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = ImagePrivacy.MASK_ALL,
                hostBounds = CapturedBounds(0, 0, 256, 256),
                pixelCapturePlaceholderLabelFor = { _, privacy -> "Image".takeIf { privacy == ImagePrivacy.MASK_ALL } }
            )
        )

        // Then
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Pixel>()).hasSize(1)
    }

    @Test
    fun `M capture the node W decompose() { looser image override nested in a stricter one }`(
        @StringForgery fakeLabel: String
    ) {
        // Given
        val fakeLeaf = node(boundsInRoot = ComposeRect(10f, 10f, 50f, 50f))
        val fakeContainer = node(children = listOf(fakeLeaf), boundsInRoot = ComposeRect(0f, 0f, 100f, 100f))
        whenever(mockSemanticsUtils.getImagePrivacyOverride(fakeContainer)).thenReturn(ImagePrivacy.MASK_ALL)
        whenever(mockSemanticsUtils.getImagePrivacyOverride(fakeLeaf)).thenReturn(ImagePrivacy.MASK_NONE)
        scene(fakeContainer)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = ImagePrivacy.MASK_NONE,
                pixelCapturePlaceholderLabelFor = { _, privacy ->
                    fakeLabel.takeIf { privacy == ImagePrivacy.MASK_ALL }
                }
            )
        )

        // Then
        val captured = checkNotNull(result)
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Pixel>()).hasSize(1)
    }

    @Test
    fun `M retain overflowing text W decompose() { drawing parent does not clip }`() {
        // Given
        val fakeChild = node(bounds = GlobalBounds(40, 0, 20, 20), boundsInRoot = ComposeRect(80f, 0f, 120f, 40f))
        text(fakeChild, forge.anAlphabeticalString())
        val fakeParent =
            node(listOf(fakeChild), GlobalBounds(0, 0, 20, 20), boundsInRoot = ComposeRect(0f, 0f, 40f, 40f))
        installModifier(fakeParent, Modifier.drawBehind {})
        scene(fakeParent)

        // When
        val result = testedPixelDecomposer.decompose(mockHost, request())

        // Then
        val captured = checkNotNull(result)
        assertThat(fakeRasterizer.callCount).isZero()
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Pixel>()).isEmpty()
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Text>().single().bounds)
            .isEqualTo(CapturedBounds(40, 0, 20, 20))
    }

    @Test
    fun `M reject host pixels W decompose() { hidden or masked drawing overflows }`(
        @BoolForgery fakeHidden: Boolean
    ) {
        // Given
        val fakeChild = node(boundsInRoot = ComposeRect(80f, 0f, 120f, 40f))
        val fakeProtected = drawingEffectNode(fakeChild)
        whenever(fakeProtected.boundsInRoot).thenReturn(ComposeRect(0f, 0f, 40f, 40f))
        if (fakeHidden) {
            whenever(mockSemanticsUtils.isNodeHidden(fakeProtected)).thenReturn(true)
        } else {
            whenever(mockSemanticsUtils.getImagePrivacyOverride(fakeProtected)).thenReturn(ImagePrivacy.MASK_ALL)
        }
        scene(fakeProtected, node(boundsInRoot = ComposeRect(80f, 0f, 120f, 40f)))

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(pixelCapturePlaceholderLabelFor = { _, privacy ->
                "Image".takeIf { privacy == ImagePrivacy.MASK_ALL }
            })
        )

        // Then
        assertThat(checkNotNull(result).wireframes).noneMatch { it is CapturedWireframe.Pixel }
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @Test
    fun `M retain crop and fallback positions W decompose() { padded outer ComposeView }`(
        @Mock mockOwner: View,
        @Mock mockSemanticsOwner: SemanticsOwner
    ) {
        // Given
        whenever((mockHost as AbstractComposeView).getChildAt(0)).thenReturn(mockOwner)
        whenever(mockOwner.left).thenReturn(20)
        whenever(mockOwner.top).thenReturn(10)
        whenever(mockOwner.getLocationOnScreen(any())).thenAnswer {
            it.getArgument<IntArray>(0).apply {
                this[0] = 20
                this[1] = 10
            }
            null
        }
        val fakeNode = node(boundsInRoot = ComposeRect(20f, 0f, 40f, 20f))
        installModifier(fakeNode, Modifier.drawBehind {})
        whenever(mockSemanticsUtils.resolveBackgroundColor(fakeNode)).thenReturn(Color.Red.value.toLong())
        whenever(mockSemanticsUtils.resolveInnerBounds(eq(fakeNode), any())).thenAnswer {
            val offset = it.getArgument<ComposeWindowOffset>(1)
            GlobalBounds(10 + offset.xDp, offset.yDp, 10, 10)
        }
        val fakeRoot = scene(fakeNode)
        whenever(mockReflectionUtils.isAndroidComposeView(mockOwner)).thenReturn(true)
        whenever(mockReflectionUtils.getSemanticsOwner(mockOwner)).thenReturn(mockSemanticsOwner)
        whenever(mockSemanticsOwner.unmergedRootSemanticsNode).thenReturn(fakeRoot)
        val testedFallbackDecomposer =
            pixelDecomposer(FakeComposeHostCaptureRasterizer { regions -> regions.map { null } })

        // When
        val result = testedPixelDecomposer.decompose(mockHost, request())
        val fallback = testedFallbackDecomposer.decompose(mockHost, request())

        // Then
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Pixel>().single().bounds)
            .isEqualTo(CapturedBounds(20, 5, 10, 10))
        assertThat(checkNotNull(fallback).wireframes.filterIsInstance<CapturedWireframe.Shape>().single().bounds)
            .isEqualTo(CapturedBounds(20, 5, 10, 10))
    }

    @ParameterizedTest
    @ValueSource(ints = [198, 200])
    fun `M apply size privacy to the outer crop W decompose() { inner layout is smaller }`(fakeCropWidthPx: Int) {
        // Given
        val fakeImage = node(
            bounds = GlobalBounds(0, 0, 60, 60),
            boundsInRoot = ComposeRect(0f, 0f, fakeCropWidthPx.toFloat(), 120f)
        )
        whenever(fakeImage.layoutInfo.coordinates.localBoundingBoxOf(any(), any()))
            .thenReturn(ComposeRect(0f, 0f, 120f, 120f))
        scene(fakeImage)

        // When
        val result = testedPixelDecomposer.decompose(mockHost, largeImageRequest())

        // Then
        val fakeAllowed = fakeCropWidthPx < 200
        assertThat(checkNotNull(result).wireframes.any { it is CapturedWireframe.Pixel }).isEqualTo(fakeAllowed)
        assertThat(fakeRasterizer.callCount).isEqualTo(if (fakeAllowed) 1 else 0)
    }

    @Test
    fun `M mask scaled images W decompose() { transformed unclipped size exceeds policy }`(
        @BoolForgery fakeNested: Boolean
    ) {
        // Given
        val fakeImage = node(bounds = GlobalBounds(0, 0, 60, 60), boundsInRoot = ComposeRect(0f, 0f, 120f, 120f))
        whenever(fakeImage.layoutInfo.coordinates.localBoundingBoxOf(any(), any()))
            .thenReturn(ComposeRect(0f, 0f, 240f, 240f))
        scene(if (fakeNested) drawingEffectNode(fakeImage) else fakeImage)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY,
                pixelCapturePlaceholderLabelFor = { bounds, _ ->
                    "Image".takeIf { bounds.width >= 100 || bounds.height >= 100 }
                }
            )
        )

        // Then
        assertThat(checkNotNull(result).wireframes).noneMatch { it is CapturedWireframe.Pixel }
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @Test
    fun `M emit Content Image placeholder W decompose() { MASK_LARGE_ONLY large source image displayed small }`() {
        // Given
        val fakeDisplayDp = forge.anInt(min = 10, max = 90)
        val fakeLabel = forge.anAlphabeticalString()
        val fakeThumbnail = node(
            bounds = GlobalBounds(0, 0, fakeDisplayDp.toLong(), fakeDisplayDp.toLong()),
            boundsInRoot = ComposeRect(0f, 0f, fakeDisplayDp * 2f, fakeDisplayDp * 2f)
        )
        whenever(mockSemanticsUtils.resolveSourceImageSizePx(fakeThumbnail)).thenReturn(
            200f to forge.anInt(min = 10, max = 180).toFloat()
        )
        scene(fakeThumbnail)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY,
                pixelCapturePlaceholderLabelFor = { bounds, _ ->
                    fakeLabel.takeIf {
                        bounds.width >= IMAGE_DIMEN_CONSIDERED_PII_IN_DP ||
                            bounds.height >= IMAGE_DIMEN_CONSIDERED_PII_IN_DP
                    }
                }
            )
        )

        // Then
        val placeholder = checkNotNull(result).wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(placeholder.label).isEqualTo(fakeLabel)
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @Test
    fun `M capture pixels W decompose() { MASK_LARGE_ONLY small source image displayed small }`() {
        // Given
        val fakeDisplayDp = forge.anInt(min = 10, max = 90)
        val fakeLabel = forge.anAlphabeticalString()
        val fakeIcon = node(
            bounds = GlobalBounds(0, 0, fakeDisplayDp.toLong(), fakeDisplayDp.toLong()),
            boundsInRoot = ComposeRect(0f, 0f, fakeDisplayDp * 2f, fakeDisplayDp * 2f)
        )
        whenever(mockSemanticsUtils.resolveSourceImageSizePx(fakeIcon)).thenReturn(
            198f to forge.anInt(min = 10, max = 198).toFloat()
        )
        scene(fakeIcon)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY,
                pixelCapturePlaceholderLabelFor = { bounds, _ ->
                    fakeLabel.takeIf {
                        bounds.width >= IMAGE_DIMEN_CONSIDERED_PII_IN_DP ||
                            bounds.height >= IMAGE_DIMEN_CONSIDERED_PII_IN_DP
                    }
                }
            )
        )

        // Then
        assertThat(checkNotNull(result).wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
    }

    @Test
    fun `M use Compose node density W decompose() { MASK_LARGE_ONLY lower node density masks source }`() {
        // Given - window screenDensity is 2f (150px / 2f = 75dp < 100dp), but Compose node density is 1f (150dp).
        val fakeDisplayDp = forge.anInt(min = 10, max = 90)
        val fakeLabel = forge.anAlphabeticalString()
        val fakeThumbnail = node(
            bounds = GlobalBounds(0, 0, fakeDisplayDp.toLong(), fakeDisplayDp.toLong()),
            boundsInRoot = ComposeRect(0f, 0f, fakeDisplayDp * 2f, fakeDisplayDp * 2f),
            density = Density(1f)
        )
        whenever(mockSemanticsUtils.resolveSourceImageSizePx(fakeThumbnail)).thenReturn(
            150f to forge.anInt(min = 10, max = 90).toFloat()
        )
        scene(fakeThumbnail)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY,
                pixelCapturePlaceholderLabelFor = { bounds, _ ->
                    fakeLabel.takeIf {
                        bounds.width >= IMAGE_DIMEN_CONSIDERED_PII_IN_DP ||
                            bounds.height >= IMAGE_DIMEN_CONSIDERED_PII_IN_DP
                    }
                }
            )
        )

        // Then
        val placeholder = checkNotNull(result).wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(placeholder.label).isEqualTo(fakeLabel)
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @Test
    fun `M use Compose node density W decompose() { MASK_LARGE_ONLY higher node density captures source }`() {
        // Given - window screenDensity is 2f (240px / 2f = 120dp >= 100dp), but Compose node density is 4f (60dp).
        val fakeDisplayDp = forge.anInt(min = 10, max = 90)
        val fakeLabel = forge.anAlphabeticalString()
        val fakeIcon = node(
            bounds = GlobalBounds(0, 0, fakeDisplayDp.toLong(), fakeDisplayDp.toLong()),
            boundsInRoot = ComposeRect(0f, 0f, fakeDisplayDp * 2f, fakeDisplayDp * 2f),
            density = Density(4f)
        )
        whenever(mockSemanticsUtils.resolveSourceImageSizePx(fakeIcon)).thenReturn(
            240f to forge.anInt(min = 10, max = 180).toFloat()
        )
        scene(fakeIcon)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY,
                pixelCapturePlaceholderLabelFor = { bounds, _ ->
                    fakeLabel.takeIf {
                        bounds.width >= IMAGE_DIMEN_CONSIDERED_PII_IN_DP ||
                            bounds.height >= IMAGE_DIMEN_CONSIDERED_PII_IN_DP
                    }
                }
            )
        )

        // Then
        assertThat(checkNotNull(result).wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
    }

    @Test
    fun `M fall back to window density W decompose() { MASK_LARGE_ONLY non-positive node density }`() {
        // Given - non-positive node density falls back to window screenDensity (2f), so 200px / 2f = 100dp masks.
        val fakeDisplayDp = forge.anInt(min = 10, max = 90)
        val fakeLabel = forge.anAlphabeticalString()
        val fakeThumbnail = node(
            bounds = GlobalBounds(0, 0, fakeDisplayDp.toLong(), fakeDisplayDp.toLong()),
            boundsInRoot = ComposeRect(0f, 0f, fakeDisplayDp * 2f, fakeDisplayDp * 2f),
            density = Density(0f)
        )
        whenever(mockSemanticsUtils.resolveSourceImageSizePx(fakeThumbnail)).thenReturn(
            200f to forge.anInt(min = 10, max = 180).toFloat()
        )
        scene(fakeThumbnail)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY,
                pixelCapturePlaceholderLabelFor = { bounds, _ ->
                    fakeLabel.takeIf {
                        bounds.width >= IMAGE_DIMEN_CONSIDERED_PII_IN_DP ||
                            bounds.height >= IMAGE_DIMEN_CONSIDERED_PII_IN_DP
                    }
                }
            )
        )

        // Then
        val placeholder = checkNotNull(result).wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(placeholder.label).isEqualTo(fakeLabel)
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @Test
    fun `M block host rasterization W decompose() { sibling uses clearAndSetSemantics }`() {
        // Given
        val fakeCleared = node(
            clearingSemantics = true,
            bounds = GlobalBounds(0, 0, 20, 20),
            boundsInRoot = ComposeRect(0f, 0f, 40f, 40f)
        )
        val fakeDisjointImage = node(
            bounds = GlobalBounds(100, 0, 20, 20),
            boundsInRoot = ComposeRect(200f, 0f, 240f, 40f)
        )
        scene(fakeCleared, fakeDisjointImage)

        // When
        val result = testedPixelDecomposer.decompose(mockHost, request())

        // Then
        val captured = checkNotNull(result)
        assertThat(captured.wireframes).noneMatch { it is CapturedWireframe.Pixel }
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.PrivacyPlaceholder>()).hasSize(1)
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @Test
    fun `M fail closed to structural fallback W decompose() { drawing container clears semantics }`(
        @BoolForgery fakeOnDescendant: Boolean
    ) {
        // Given
        val fakeText = forge.anAlphabeticalString()
        val fakeChild = node(clearingSemantics = fakeOnDescendant)
        text(fakeChild, fakeText)
        val fakeParent = node(children = listOf(fakeChild), clearingSemantics = !fakeOnDescendant)
        installModifier(fakeParent, Modifier.drawBehind {})
        whenever(mockSemanticsUtils.resolveBackgroundColor(fakeParent)).thenReturn(Color.Red.value.toLong())
        scene(fakeParent)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(privacy = TextAndInputPrivacy.MASK_ALL_INPUTS)
        )

        // Then
        val captured = checkNotNull(result)
        assertThat(captured.wireframes).noneMatch { it is CapturedWireframe.Pixel }
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Shape>()).hasSize(1)
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Text>().single().text).isEqualTo(fakeText)
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @Test
    fun `M keep structural masked Text W decompose() { drawing container with Text under MASK_ALL }`() {
        // Given
        val fakeText = forge.anAlphabeticalString()
        val fakeChild = node()
        fakeChild.config[SemanticsProperties.Text] = listOf(AnnotatedString(fakeText))
        text(fakeChild, fakeText)
        val fakeParent = drawingEffectNode(fakeChild)
        whenever(mockSemanticsUtils.resolveBackgroundColor(fakeParent)).thenReturn(Color.Red.value.toLong())
        scene(fakeParent)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(privacy = TextAndInputPrivacy.MASK_ALL)
        )

        // Then
        val captured = checkNotNull(result)
        assertThat(captured.wireframes).noneMatch { it is CapturedWireframe.Pixel }
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Shape>()).hasSize(1)
        val textWireframe = captured.wireframes.filterIsInstance<CapturedWireframe.Text>().single()
        assertThat(textWireframe.text).isEqualTo("x".repeat(fakeText.length))
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @Test
    fun `M keep structural masked Text W decompose() { descendant MASK_ALL text privacy override }`(
        @BoolForgery fakeOverrideOnIntermediate: Boolean
    ) {
        // Given
        val fakeText = forge.anAlphabeticalString()
        val fakeTextLeaf = node()
        fakeTextLeaf.config[SemanticsProperties.Text] = listOf(AnnotatedString(fakeText))
        text(fakeTextLeaf, fakeText)
        val fakeIntermediate = node(children = listOf(fakeTextLeaf))
        whenever(
            mockSemanticsUtils.getTextAndInputPrivacyOverride(
                if (fakeOverrideOnIntermediate) fakeIntermediate else fakeTextLeaf
            )
        ).thenReturn(TextAndInputPrivacy.MASK_ALL)
        val fakeParent = drawingEffectNode(fakeIntermediate)
        whenever(mockSemanticsUtils.resolveBackgroundColor(fakeParent)).thenReturn(Color.Red.value.toLong())
        scene(fakeParent)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(privacy = TextAndInputPrivacy.MASK_ALL_INPUTS)
        )

        // Then
        val captured = checkNotNull(result)
        assertThat(captured.wireframes).noneMatch { it is CapturedWireframe.Pixel }
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Shape>()).hasSize(1)
        val textWireframe = captured.wireframes.filterIsInstance<CapturedWireframe.Text>().single()
        assertThat(textWireframe.text).isEqualTo("x".repeat(fakeText.length))
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @Test
    fun `M keep structural masked Text W decompose() { GetTextLayoutResult without Text under MASK_ALL }`() {
        // Given
        val fakeText = forge.anAlphabeticalString()
        val fakeChild = node()
        fakeChild.config[SemanticsActions.GetTextLayoutResult] = AccessibilityAction(null) { false }
        text(fakeChild, fakeText)
        val fakeParent = drawingEffectNode(fakeChild)
        whenever(mockSemanticsUtils.resolveBackgroundColor(fakeParent)).thenReturn(Color.Red.value.toLong())
        scene(fakeParent)

        // When
        val maskedResult = checkNotNull(
            testedPixelDecomposer.decompose(
                mockHost,
                request(privacy = TextAndInputPrivacy.MASK_ALL)
            )
        )
        val inputsOnlyResult = checkNotNull(
            testedPixelDecomposer.decompose(
                mockHost,
                request(privacy = TextAndInputPrivacy.MASK_ALL_INPUTS)
            )
        )

        // Then
        assertThat(maskedResult.wireframes).noneMatch { it is CapturedWireframe.Pixel }
        assertThat(maskedResult.wireframes.filterIsInstance<CapturedWireframe.Shape>()).hasSize(1)
        assertThat(maskedResult.wireframes.filterIsInstance<CapturedWireframe.Text>().single().text)
            .isEqualTo("x".repeat(fakeText.length))
        assertThat(inputsOnlyResult.wireframes.filterIsInstance<CapturedWireframe.Pixel>()).hasSize(1)
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
    }

    @Test
    fun `M queue pixel capture W decompose() { drawing container with non-input Text under MASK_ALL_INPUTS }`() {
        // Given
        val fakeText = forge.anAlphabeticalString()
        val fakeChild = node()
        fakeChild.config[SemanticsProperties.Text] = listOf(AnnotatedString(fakeText))
        text(fakeChild, fakeText)
        val fakeParent = drawingEffectNode(fakeChild)
        whenever(mockSemanticsUtils.resolveBackgroundColor(fakeParent)).thenReturn(Color.Red.value.toLong())
        scene(fakeParent)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(privacy = TextAndInputPrivacy.MASK_ALL_INPUTS)
        )

        // Then
        val captured = checkNotNull(result)
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Pixel>()).hasSize(1)
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Text>().single().text).isEqualTo(fakeText)
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
    }

    @Test
    fun `M keep structural content W decompose() { drawing crop is denied or unavailable }`(
        @BoolForgery fakePrivacyDenied: Boolean
    ) {
        // Given
        val fakeChild = node()
        val fakeParent = drawingEffectNode(fakeChild)
        text(fakeChild, forge.anAlphabeticalString())
        whenever(mockSemanticsUtils.resolveBackgroundColor(fakeParent)).thenReturn(Color.Red.value.toLong())
        scene(fakeParent)
        val testedDecomposer = pixelDecomposer(FakeComposeHostCaptureRasterizer { regions -> regions.map { null } })

        // When
        val result = testedDecomposer.decompose(
            mockHost,
            request(
                pixelCapturePlaceholderLabelFor = { _, _ -> "Image".takeIf { fakePrivacyDenied } }
            )
        )

        // Then
        val captured = checkNotNull(result)
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Shape>()).hasSize(1)
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Text>()).hasSize(1)
        assertThat(captured.wireframes).noneMatch { it is CapturedWireframe.Pixel }
    }

    @Test
    fun `M reject overlapping crops W decompose() { preserve disjoint crops }`(@BoolForgery fakeOverlap: Boolean) {
        // Given
        scene(
            node(),
            node(
                boundsInRoot = if (fakeOverlap) {
                    ComposeRect(10f, 20f, 40f, 60f)
                } else {
                    ComposeRect(100f, 100f, 140f, 140f)
                }
            )
        )

        // When
        val result = testedPixelDecomposer.decompose(mockHost, request())

        // Then
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Pixel>())
            .hasSize(if (fakeOverlap) 0 else 2)
        assertThat(fakeRasterizer.callCount).isEqualTo(if (fakeOverlap) 0 else 1)
    }

    @Test
    fun `M avoid compositing structural content twice W decompose() { crop overlaps a background }`() {
        // Given
        val fakeBackground = node()
        whenever(mockSemanticsUtils.resolveBackgroundColor(fakeBackground)).thenReturn(Color.Red.value.toLong())
        scene(fakeBackground, node())

        // When
        val result = testedPixelDecomposer.decompose(mockHost, request())

        // Then
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Shape>()).hasSize(1)
        assertThat(checkNotNull(result).wireframes).noneMatch { it is CapturedWireframe.Pixel }
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @Test
    fun `M queue pixel capture and keep background fallback W decompose() { Image with background }`(
        @Mock mockImageBitmap: ImageBitmap
    ) {
        // Given
        val fakeSizeDp = forge.anInt(min = 10, max = 80)
        val fakeImage = node(
            bounds = GlobalBounds(0, 0, fakeSizeDp.toLong(), fakeSizeDp.toLong()),
            boundsInRoot = ComposeRect(0f, 0f, fakeSizeDp * 2f, fakeSizeDp * 2f)
        )
        val fakeBackground = Modifier.background(Color.Red)
        installModifier(
            fakeImage,
            Modifier.size(fakeSizeDp.dp).then(fakeBackground).paint(BitmapPainter(mockImageBitmap))
        )
        whenever(mockSemanticsUtils.resolveBackgroundColor(fakeImage)).thenReturn(Color.Red.value.toLong())
        whenever(mockReflectionUtils.isBackgroundElement(fakeBackground)).thenReturn(true)
        whenever(mockReflectionUtils.getColor(fakeBackground)).thenReturn(Color.Red.value.toLong())
        whenever(mockReflectionUtils.getShape(fakeBackground)).thenReturn(RectangleShape)
        scene(fakeImage)
        val testedFallbackDecomposer =
            pixelDecomposer(FakeComposeHostCaptureRasterizer { regions -> regions.map { null } })

        // When
        val captured = checkNotNull(testedPixelDecomposer.decompose(mockHost, request()))
        val fallback = checkNotNull(testedFallbackDecomposer.decompose(mockHost, request()))

        // Then
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Pixel>()).hasSize(1)
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Shape>()).hasSize(1)
        assertThat(captured.nodes.single().children).hasSize(2)
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
        assertThat(fallback.wireframes.filterIsInstance<CapturedWireframe.Shape>()).hasSize(1)
        assertThat(fallback.wireframes).noneMatch { it is CapturedWireframe.Pixel }
        assertThat(fallback.wireframes).noneMatch { it is CapturedWireframe.PrivacyPlaceholder }
        assertThat(fallback.nodes.single().children).hasSize(1)
    }

    @Test
    fun `M stay structural without pixel capture W decompose() { pure Box with background }`() {
        // Given
        scene(structuralBackgroundNode())

        // When
        val result = testedPixelDecomposer.decompose(mockHost, request())

        // Then
        val captured = checkNotNull(result)
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Shape>()).hasSize(1)
        assertThat(captured.wireframes).noneMatch { it is CapturedWireframe.Pixel }
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @Test
    fun `M keep disjoint crops W decompose() { large solid background is a layout leaf }`() {
        // Given
        val fakeBackground = structuralBackgroundNode()
        scene(fakeBackground, node(boundsInRoot = ComposeRect(400f, 0f, 440f, 40f)))

        // When
        val result = testedPixelDecomposer.decompose(mockHost, largeImageRequest())

        // Then
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Shape>()).hasSize(1)
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
        assertThat(fakeRasterizer.lastRegions).containsExactly(Rect(400, 0, 440, 40))
    }

    @Test
    fun `M keep disjoint crops W decompose() { solid background is culled }`() {
        // Given
        offscreenBackgroundScene(structuralBackgroundNode())

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            largeImageRequest(hostBounds = CapturedBounds(0, 0, 256, 256))
        )

        // Then
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Pixel>()).hasSize(1)
        assertThat(fakeRasterizer.lastRegions).containsExactly(Rect(0, 300, 40, 340))
    }

    @Test
    fun `M protect host pixels W decompose() { culled background has a nonsemantic child }`(
        @Mock mockLayoutChild: LayoutInfo
    ) {
        // Given
        offscreenBackgroundScene(structuralBackgroundNode(layoutChildren = listOf(mockLayoutChild)))

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            largeImageRequest(hostBounds = CapturedBounds(0, 0, 256, 256))
        )

        // Then
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Pixel>()).isEmpty()
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @Test
    fun `M protect host pixels W decompose() { background has a nonsemantic layout child }`(
        @Mock mockLayoutChild: LayoutInfo
    ) {
        // Given
        val fakeBackground = structuralBackgroundNode(layoutChildren = listOf(mockLayoutChild))
        scene(fakeBackground, node(boundsInRoot = ComposeRect(400f, 0f, 440f, 40f)))

        // When
        val result = testedPixelDecomposer.decompose(mockHost, largeImageRequest())

        // Then
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Shape>()).hasSize(1)
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @Test
    fun `M protect host pixels W decompose() { background also has a painter }`(@Mock mockImage: ImageBitmap) {
        // Given
        whenever(mockImage.width).thenReturn(20)
        whenever(mockImage.height).thenReturn(20)
        val fakeBackground = structuralBackgroundNode(extra = Modifier.paint(BitmapPainter(mockImage)))
        scene(fakeBackground, node(boundsInRoot = ComposeRect(400f, 0f, 440f, 40f)))

        // When
        val result = testedPixelDecomposer.decompose(mockHost, largeImageRequest())

        // Then
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Shape>()).hasSize(1)
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @Test
    fun `M protect host pixels W decompose() { background has an arbitrary outline }`() {
        // Given
        val fakeBackground = structuralBackgroundNode(shape = GenericShape { _, _ -> })
        scene(fakeBackground, node(boundsInRoot = ComposeRect(400f, 0f, 440f, 40f)))

        // When
        val result = testedPixelDecomposer.decompose(mockHost, largeImageRequest())

        // Then
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Shape>()).hasSize(1)
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @Test
    fun `M propagate fatal layout errors W decompose()`() {
        // Given
        val fakeBackground = structuralBackgroundNode()
        scene(fakeBackground, node(boundsInRoot = ComposeRect(400f, 0f, 440f, 40f)))
        val fakeFailure = OutOfMemoryError()
        val fakeChildrenGetter = fakeBackground.layoutInfo.javaClass.getDeclaredMethod("getChildren\$ui_release")
        whenever(fakeChildrenGetter.invoke(fakeBackground.layoutInfo)).thenThrow(fakeFailure)

        // When / Then
        val failure = assertThrows<OutOfMemoryError> {
            testedPixelDecomposer.decompose(mockHost, largeImageRequest())
        }
        assertThat(failure).isSameAs(fakeFailure)
    }

    @Nested
    inner class PixelFallbackRegressions {
        @Test
        fun `M mask overlapping crops W decompose() { size-masked image in either traversal order }`(
            @BoolForgery fakeImageFirst: Boolean
        ) {
            // Given
            val photo = node(bounds = GlobalBounds(0, 0, 300, 300), boundsInRoot = ComposeRect(0f, 0f, 48f, 48f))
            val overlay = node(bounds = GlobalBounds(0, 0, 24, 24), boundsInRoot = ComposeRect(0f, 0f, 48f, 48f))
            scene(*(if (fakeImageFirst) arrayOf(photo, overlay) else arrayOf(overlay, photo)))

            // When
            val result = testedPixelDecomposer.decompose(mockHost, sizeMaskedRequest())

            // Then
            assertThat(checkNotNull(result).wireframes).hasSize(2)
                .allMatch { it is CapturedWireframe.PrivacyPlaceholder }
            assertThat(fakeRasterizer.callCount).isZero()
        }

        @Test
        fun `M walk restricted descendants W decompose() { small drawing parent contains a size-masked image }`() {
            // Given
            val photo = node(bounds = GlobalBounds(0, 0, 300, 300))
            scene(drawingEffectNode(photo))

            // When
            val result = testedPixelDecomposer.decompose(mockHost, sizeMaskedRequest())

            // Then
            assertThat(checkNotNull(result).wireframes).noneMatch { it is CapturedWireframe.Pixel }
            assertThat(fakeRasterizer.callCount).isZero()
        }

        @Test
        fun `M capture real drawing elements W decompose() { containers retain their custom drawing }`() {
            // Given
            val modifiers = listOf(
                Modifier.drawBehind {},
                Modifier.drawWithContent { drawContent() },
                Modifier.drawWithCache { onDrawBehind {} }
            )

            modifiers.forEachIndexed { index, modifier ->
                val child = node()
                text(child, forge.anAlphabeticalString())
                val parent = drawingEffectNode(child, modifier)
                whenever(mockSemanticsUtils.resolveBackgroundColor(parent)).thenReturn(Color.Red.value.toLong())
                scene(parent)

                // When
                val result = testedPixelDecomposer.decompose(mockHost, request())

                // Then
                assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Pixel>()).hasSize(1)
                assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Text>()).hasSize(1)
                assertThat(fakeRasterizer.callCount).isEqualTo(index + 1)
            }
        }

        @Test
        fun `M match wireframe bounds to the crop W decompose() { clipped measured bounds }`() {
            // Given
            scene(node(bounds = GlobalBounds(-20, 10, 100, 40), boundsInRoot = ComposeRect(0f, 20f, 160f, 100f)))
            doAnswer {
                val location = it.getArgument<IntArray>(0)
                location[0] = 100
                location[1] = 200
                null
            }.whenever(mockHost).getLocationOnScreen(any())

            // When
            val result = testedPixelDecomposer.decompose(mockHost, request())

            // Then
            val pixel = checkNotNull(result).wireframes.single() as CapturedWireframe.Pixel
            assertThat(pixel.bounds).isEqualTo(CapturedBounds(50, 110, 80, 40))
            assertThat(fakeRasterizer.lastRegions).containsExactly(Rect(0, 20, 160, 100))
        }

        @Test
        fun `M use returned crop dimensions W decompose() { host bitmap clamps the region }`() {
            // Given
            scene(node(boundsInRoot = ComposeRect(80f, 80f, 200f, 200f)))
            val stubBitmap: Bitmap = mock {
                on { width } doReturn 40
                on { height } doReturn 20
            }
            val testedClippedDecomposer = pixelDecomposer(FakeComposeHostCaptureRasterizer { listOf(stubBitmap) })

            // When
            val result = testedClippedDecomposer.decompose(mockHost, request())

            // Then
            val pixel = checkNotNull(result).wireframes.single() as CapturedWireframe.Pixel
            assertThat(pixel.bounds).isEqualTo(CapturedBounds(40, 40, 20, 10))
        }

        @Test
        fun `M retain opacity and structural content W decompose() { only affected pixels become placeholders }`() {
            // Given
            val image = node()
            val parent = node(children = listOf(image))
            text(parent, forge.anAlphabeticalString())
            installModifier(parent, Modifier.graphicsLayer(alpha = 0.5f))
            scene(parent, node(boundsInRoot = ComposeRect(200f, 200f, 240f, 240f)))

            // When
            val result = testedPixelDecomposer.decompose(mockHost, request())

            // Then
            val captured = checkNotNull(result)
            assertThat(captured.nodes.flatMap { it.modifiers }).containsExactly(CapturedModifier.Opacity(0.5))
            assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Text>()).hasSize(1)
            assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.PrivacyPlaceholder>()).hasSize(1)
            assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Pixel>()).hasSize(1)
        }

        @Test
        fun `M keep baked opacity W decompose() { opacity belongs to the pixel node itself }`() {
            // Given
            val image = node()
            installModifier(image, Modifier.graphicsLayer(alpha = 0.5f))
            scene(image)

            // When
            val result = testedPixelDecomposer.decompose(mockHost, request())

            // Then
            val captured = checkNotNull(result)
            assertThat(captured.wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
            assertThat(captured.nodes.flatMap { it.modifiers }).isEmpty()
        }

        private fun sizeMaskedRequest() = request(
            imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY,
            pixelCapturePlaceholderLabelFor = { bounds, _ ->
                "size-masked".takeIf {
                    bounds.width >= IMAGE_DIMEN_CONSIDERED_PII_IN_DP ||
                        bounds.height >= IMAGE_DIMEN_CONSIDERED_PII_IN_DP
                }
            }
        )
    }

    @Nested
    inner class Rasterization {
        private val ownerClass = Class.forName("androidx.compose.ui.platform.AndroidComposeView")
        private val mockHost = mockJavaClass(ownerClass) as View
        private val dispatchDraw = ownerClass.getDeclaredMethod("dispatchDraw", Canvas::class.java).apply {
            isAccessible = true
        }
        private val layoutDelegateField = ownerClass.getDeclaredField("measureAndLayoutDelegate").apply {
            isAccessible = true
        }
        private val mockLayoutDelegate = mockJavaClass(layoutDelegateField.type)

        @Mock
        lateinit var mockBitmap: Bitmap

        @Mock
        lateinit var mockCrop: Bitmap

        private val testedRasterizer = DefaultComposeHostCaptureRasterizer()

        @BeforeEach
        fun setUpOwner() {
            layoutDelegateField.set(mockHost, mockLayoutDelegate)
            whenever(mockHost.isAttachedToWindow).thenReturn(true)
        }

        @ParameterizedTest
        @ValueSource(strings = ["getHasPendingMeasureOrLayout", "getHasPendingOnPositionedCallbacks"])
        fun `M defer pending layout and allow a fresh capture W captureRegions()`(fakePendingGetter: String) {
            // Given
            whenever(mockHost.width).thenReturn(24)
            whenever(mockHost.height).thenReturn(24)
            whenever(mockBitmap.width).thenReturn(24)
            whenever(mockBitmap.height).thenReturn(24)
            val fakeGetter = layoutDelegateField.type.getMethod(fakePendingGetter)
            whenever(fakeGetter.invoke(mockLayoutDelegate)).thenReturn(true)
            mockStatic(Bitmap::class.java).use { factory ->
                factory.`when`<Bitmap> { Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
                factory.`when`<Bitmap> { Bitmap.createBitmap(mockBitmap, 0, 0, 12, 12) }.thenReturn(mockCrop)
                mockConstruction(Canvas::class.java).use { canvases ->
                    // When
                    val pending = testedRasterizer.captureRegions(
                        mockHost,
                        listOf(Rect(0, 0, 12, 12)),
                        mockLogger
                    ) { true }

                    // Then
                    assertThat(pending).containsExactly(null)
                    factory.verifyNoInteractions()
                    dispatchDraw.invoke(verify(mockHost, never()), any<Canvas>())

                    // When
                    whenever(fakeGetter.invoke(mockLayoutDelegate)).thenReturn(false)
                    val fresh = testedRasterizer.captureRegions(
                        mockHost,
                        listOf(Rect(0, 0, 12, 12)),
                        mockLogger
                    ) { true }

                    // Then
                    assertThat(fresh).containsExactly(mockCrop)
                    dispatchDraw.invoke(verify(mockHost), canvases.constructed().single())
                }
            }
        }

        @Test
        fun `M avoid allocation W captureRegions() { layout preflight consumes deadline }`() {
            // Given
            whenever(mockHost.width).thenReturn(24)
            whenever(mockHost.height).thenReturn(24)
            var fakeActive = true
            val fakeGetter = layoutDelegateField.type.getMethod("getHasPendingOnPositionedCallbacks")
            whenever(fakeGetter.invoke(mockLayoutDelegate)).thenAnswer {
                fakeActive = false
                false
            }
            mockStatic(Bitmap::class.java).use { factory ->
                // When
                val result = testedRasterizer.captureRegions(mockHost, listOf(Rect(0, 0, 12, 12)), mockLogger) {
                    fakeActive
                }

                // Then
                assertThat(result).containsExactly(null)
                factory.verifyNoInteractions()
            }
        }

        @Test
        fun `M avoid allocation W captureRegions() { layout state unavailable }`() {
            // Given
            whenever(mockHost.width).thenReturn(24)
            whenever(mockHost.height).thenReturn(24)
            layoutDelegateField.set(mockHost, null)
            mockStatic(Bitmap::class.java).use { factory ->
                // When
                val result = testedRasterizer.captureRegions(mockHost, listOf(Rect(0, 0, 12, 12)), mockLogger) { true }

                // Then
                assertThat(result).containsExactly(null)
                factory.verifyNoInteractions()
            }
        }

        @Test
        fun `M avoid allocation W captureRegions() { Compose owner detached }`() {
            // Given
            whenever(mockHost.width).thenReturn(24)
            whenever(mockHost.height).thenReturn(24)
            whenever(mockHost.isAttachedToWindow).thenReturn(false)
            mockStatic(Bitmap::class.java).use { factory ->
                // When
                val result = testedRasterizer.captureRegions(mockHost, listOf(Rect(0, 0, 12, 12)), mockLogger) { true }

                // Then
                assertThat(result).containsExactly(null)
                factory.verifyNoInteractions()
            }
        }

        @ParameterizedTest
        @ValueSource(booleans = [false, true])
        fun `M skip drawing W captureRegions() { expiry before or during allocation }`(
            fakeExpireDuringAllocation: Boolean
        ) {
            // Given
            whenever(mockHost.width).thenReturn(24)
            whenever(mockHost.height).thenReturn(24)
            var fakeActive = fakeExpireDuringAllocation
            mockStatic(Bitmap::class.java).use { factory ->
                factory.`when`<Bitmap> { Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888) }.thenAnswer {
                    fakeActive = false
                    mockBitmap
                }
                mockConstruction(Canvas::class.java).use {
                    // When
                    val result = testedRasterizer.captureRegions(mockHost, listOf(Rect(0, 0, 24, 24)), mockLogger) {
                        fakeActive
                    }

                    // Then
                    assertThat(result).containsExactly(null)
                    dispatchDraw.invoke(verify(mockHost, never()), any<Canvas>())
                    factory.verify(
                        { Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888) },
                        times(if (fakeExpireDuringAllocation) 1 else 0)
                    )
                    verify(mockBitmap, times(if (fakeExpireDuringAllocation) 1 else 0)).recycle()
                }
            }
        }

        @Test
        fun `M stop allocating crops W captureRegions() { first crop consumes deadline }`() {
            // Given
            whenever(mockHost.width).thenReturn(24)
            whenever(mockHost.height).thenReturn(24)
            whenever(mockBitmap.width).thenReturn(24)
            whenever(mockBitmap.height).thenReturn(24)
            whenever(mockCrop.width).thenReturn(12)
            whenever(mockCrop.height).thenReturn(12)
            var fakeActive = true
            mockStatic(Bitmap::class.java).use { factory ->
                factory.`when`<Bitmap> { Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
                factory.`when`<Bitmap> { Bitmap.createBitmap(mockBitmap, 0, 0, 12, 12) }.thenAnswer {
                    fakeActive = false
                    mockCrop
                }
                mockConstruction(Canvas::class.java).use {
                    // When
                    val result = testedRasterizer.captureRegions(
                        mockHost,
                        listOf(Rect(0, 0, 12, 12), Rect(12, 0, 24, 12)),
                        mockLogger
                    ) { fakeActive }

                    // Then
                    assertThat(result).containsExactly(mockCrop, null)
                    factory.verify({ Bitmap.createBitmap(mockBitmap, 12, 0, 12, 12) }, never())
                }
            }
        }

        @Test
        fun `M avoid allocation W captureRegions() { host exceeds the raster budget }`() {
            // Given
            whenever(mockHost.width).thenReturn(1080)
            whenever(mockHost.height).thenReturn(20_000)

            mockStatic(Bitmap::class.java).use { factory ->
                // When
                val result = testedRasterizer.captureRegions(mockHost, listOf(Rect(0, 0, 24, 24)), mockLogger) { true }

                // Then
                assertThat(result).containsExactly(null)
                factory.verifyNoInteractions()
                dispatchDraw.invoke(verify(mockHost, never()), any<Canvas>())
            }
        }

        @Test
        fun `M draw once and clamp crops W captureRegions() { host at the 10 MiB boundary }`() {
            // Given
            whenever(mockHost.width).thenReturn(1280)
            whenever(mockHost.height).thenReturn(2048)
            whenever(mockBitmap.width).thenReturn(1280)
            whenever(mockBitmap.height).thenReturn(2048)

            mockStatic(Bitmap::class.java).use { factory ->
                factory.`when`<Bitmap> {
                    Bitmap.createBitmap(1280, 2048, Bitmap.Config.ARGB_8888)
                }.thenReturn(mockBitmap)
                factory.`when`<Bitmap> { Bitmap.createBitmap(mockBitmap, 0, 0, 24, 24) }.thenReturn(mockCrop)
                mockConstruction(Canvas::class.java).use { canvases ->
                    // When
                    val result = testedRasterizer.captureRegions(mockHost, listOf(Rect(-10, -10, 24, 24)), mockLogger) {
                        true
                    }

                    // Then
                    assertThat(result).containsExactly(mockCrop)
                    dispatchDraw.invoke(verify(mockHost), canvases.constructed().single())
                    verify(mockHost, never()).draw(any())
                }
            }
        }

        @Test
        fun `M avoid allocation W captureRegions() { host is not a Compose owner }`(@Mock mockView: View) {
            // Given
            whenever(mockView.width).thenReturn(24)
            whenever(mockView.height).thenReturn(24)
            mockStatic(Bitmap::class.java).use { factory ->
                // When
                val result = testedRasterizer.captureRegions(mockView, listOf(Rect(0, 0, 24, 24)), mockLogger) { true }

                // Then
                assertThat(result).containsExactly(null)
                factory.verifyNoInteractions()
                verify(mockView, never()).draw(any())
            }
        }

        @Test
        fun `M avoid allocation W captureRegions() { geometry preflight exhausts deadline }`() {
            // Given
            var fakeActive = true
            whenever(mockHost.width).thenReturn(24)
            whenever(mockHost.height).thenAnswer {
                fakeActive = false
                24
            }
            mockStatic(Bitmap::class.java).use { factory ->
                // When
                val result = testedRasterizer.captureRegions(mockHost, listOf(Rect(0, 0, 24, 24)), mockLogger) {
                    fakeActive
                }

                // Then
                assertThat(result).containsExactly(null)
                factory.verifyNoInteractions()
            }
        }

        @Test
        fun `M propagate fatal drawing errors W captureRegions()`() {
            // Given
            val fakeFailure = OutOfMemoryError()
            whenever(mockHost.width).thenReturn(24)
            whenever(mockHost.height).thenReturn(24)
            whenever(dispatchDraw.invoke(mockHost, any<Canvas>())).thenThrow(fakeFailure)
            mockStatic(Bitmap::class.java).use { factory ->
                factory.`when`<Bitmap> { Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
                mockConstruction(Canvas::class.java).use {
                    // When
                    val failure = assertThrows<OutOfMemoryError> {
                        testedRasterizer.captureRegions(mockHost, listOf(Rect(0, 0, 24, 24)), mockLogger) { true }
                    }

                    // Then
                    assertThat(failure).isSameAs(fakeFailure)
                }
            }
        }

        @Test
        fun `M cap total crop allocation W captureRegions() { many large partial crops }`() {
            // Given
            whenever(mockHost.width).thenReturn(1000)
            whenever(mockHost.height).thenReturn(1000)
            whenever(mockBitmap.width).thenReturn(1000)
            whenever(mockBitmap.height).thenReturn(1000)
            whenever(mockCrop.width).thenReturn(900)
            whenever(mockCrop.height).thenReturn(900)
            mockStatic(Bitmap::class.java).use { factory ->
                factory.`when`<Bitmap> {
                    Bitmap.createBitmap(1000, 1000, Bitmap.Config.ARGB_8888)
                }.thenReturn(mockBitmap)
                factory.`when`<Bitmap> { Bitmap.createBitmap(mockBitmap, 0, 0, 900, 900) }.thenReturn(mockCrop)
                mockConstruction(Canvas::class.java).use {
                    // When
                    val result = testedRasterizer.captureRegions(
                        mockHost,
                        List(32) {
                            Rect(0, 0, 900, 900)
                        },
                        mockLogger
                    ) { true }

                    // Then
                    assertThat(result.filterNotNull()).hasSize(3)
                    assertThat(result.count { bitmap -> bitmap == null }).isEqualTo(29)
                }
            }
        }

        @ParameterizedTest
        @ValueSource(strings = ["AssertionError", "LinkageError"])
        fun `M recycle report and retain fallback W decompose() { recoverable draw error }`(
            fakeErrorKind: String
        ) {
            // Given
            val fakeMessage = forge.anAlphabeticalString()
            val fakeError: Error = when (fakeErrorKind) {
                "AssertionError" -> AssertionError(fakeMessage)
                else -> NoSuchMethodError(fakeMessage)
            }
            val fakeText = forge.anAlphabeticalString()
            val fakeChild = node(
                bounds = GlobalBounds(0, 0, 12, 12),
                boundsInRoot = ComposeRect(0f, 0f, 24f, 24f)
            )
            text(fakeChild, fakeText)
            val fakeParent = node(
                children = listOf(fakeChild),
                bounds = GlobalBounds(0, 0, 12, 12),
                boundsInRoot = ComposeRect(0f, 0f, 24f, 24f)
            )
            installModifier(fakeParent, Modifier.drawBehind {})
            whenever(mockSemanticsUtils.resolveBackgroundColor(fakeParent)).thenReturn(Color.Red.value.toLong())
            val fakeRoot = node(children = listOf(fakeParent))
            val mockSemanticsOwner: SemanticsOwner = mock {
                on { unmergedRootSemanticsNode } doReturn fakeRoot
            }
            whenever(mockReflectionUtils.isAndroidComposeView(mockHost)).thenReturn(true)
            whenever(mockReflectionUtils.getSemanticsOwner(mockHost)).thenReturn(mockSemanticsOwner)
            whenever(mockHost.width).thenReturn(24)
            whenever(mockHost.height).thenReturn(24)
            whenever(dispatchDraw.invoke(mockHost, any<Canvas>())).thenThrow(fakeError)

            mockStatic(Bitmap::class.java).use { factory ->
                factory.`when`<Bitmap> { Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
                mockConstruction(Canvas::class.java).use {
                    // When
                    val regions = testedRasterizer.captureRegions(mockHost, listOf(Rect(0, 0, 24, 24)), mockLogger) {
                        true
                    }
                    val decomposed = pixelDecomposer(testedRasterizer).decompose(
                        mockHost,
                        request(privacy = TextAndInputPrivacy.MASK_ALL_INPUTS)
                    )

                    // Then
                    assertThat(regions).containsExactly(null)
                    val captured = checkNotNull(decomposed)
                    assertThat(captured.wireframes).noneMatch { wireframe -> wireframe is CapturedWireframe.Pixel }
                    assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Shape>()).hasSize(1)
                    assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Text>().single().text)
                        .isEqualTo(fakeText)
                    assertThat(fakeIsIncompatible.get()).isFalse()
                    verify(mockBitmap, times(2)).recycle()
                    mockLogger.verifyLog(
                        InternalLogger.Level.WARN,
                        InternalLogger.Target.TELEMETRY,
                        "Failed to rasterize Compose host for pixel-fallback capture",
                        throwableClass = InvocationTargetException::class.java,
                        onlyOnce = true,
                        mode = times(2)
                    )
                }
            }
        }

        @Test
        fun `M recycle and report once W captureRegions() { drawing fails }`() {
            // Given
            val fakeError = IllegalArgumentException("Software rendering does not support hardware bitmaps")
            whenever(mockHost.width).thenReturn(24)
            whenever(mockHost.height).thenReturn(24)
            whenever(dispatchDraw.invoke(mockHost, any<Canvas>())).thenThrow(fakeError)

            mockStatic(Bitmap::class.java).use { factory ->
                factory.`when`<Bitmap> { Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
                mockConstruction(Canvas::class.java).use {
                    // When
                    val result = testedRasterizer.captureRegions(mockHost, listOf(Rect(0, 0, 24, 24)), mockLogger) {
                        true
                    }

                    // Then
                    assertThat(result).containsExactly(null)
                    verify(mockBitmap).recycle()
                    mockLogger.verifyLog(
                        InternalLogger.Level.WARN,
                        InternalLogger.Target.TELEMETRY,
                        "Failed to rasterize Compose host for pixel-fallback capture",
                        throwable = fakeError,
                        onlyOnce = true
                    )
                }
            }
        }
    }

    private fun offscreenBackgroundScene(background: SemanticsNode) {
        whenever(mockHost.width).thenReturn(512)
        whenever(mockHost.height).thenReturn(512)
        whenever(mockSemanticsUtils.resolveInnerBounds(eq(background), any()))
            .thenReturn(GlobalBounds(2000, 0, 120, 120))
        whenever(background.boundsInRoot).thenReturn(ComposeRect(4000f, 0f, 4240f, 240f))
        val fakeCandidate = node(
            bounds = GlobalBounds(0, 150, 20, 20),
            boundsInRoot = ComposeRect(0f, 300f, 40f, 340f)
        )
        val fakeCulledLeaves = List(MIN_CULLING_SIBLINGS - 2) {
            node(bounds = GlobalBounds(2000, 0, 20, 20), boundsInRoot = ComposeRect(4000f, 0f, 4040f, 40f))
        }
        scene(background, fakeCandidate, *fakeCulledLeaves.toTypedArray())
    }

    private fun imagePrivacyRequest(shouldContinue: () -> Boolean = { true }) = request(
        shouldContinue = shouldContinue,
        pixelCapturePlaceholderLabelFor = { bounds, privacy ->
            "Image".takeIf {
                privacy == ImagePrivacy.MASK_ALL ||
                    (privacy == ImagePrivacy.MASK_LARGE_ONLY && (bounds.width >= 100 || bounds.height >= 100))
            }
        }
    )

    private fun largeImageRequest(hostBounds: CapturedBounds? = CapturedBounds(0, 0, 1000, 1000)) = request(
        hostBounds = hostBounds,
        imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY,
        pixelCapturePlaceholderLabelFor = { bounds, _ ->
            "Image".takeIf { bounds.width >= 100 || bounds.height >= 100 }
        }
    )

    private fun structuralBackgroundNode(
        layoutChildren: List<LayoutInfo> = emptyList(),
        extra: Modifier = Modifier,
        shape: Shape = RectangleShape
    ): SemanticsNode {
        val fakeNode = node(bounds = GlobalBounds(0, 0, 120, 120), boundsInRoot = ComposeRect(0f, 0f, 240f, 240f))
        val fakeBackground = Modifier.background(Color.Red, shape)
        installModifier(fakeNode, Modifier.size(120.dp).then(fakeBackground).then(extra).semantics {})
        whenever(mockSemanticsUtils.resolveBackgroundColor(fakeNode)).thenReturn(Color.Red.value.toLong())
        whenever(mockReflectionUtils.isBackgroundElement(fakeBackground)).thenReturn(true)
        whenever(mockReflectionUtils.getColor(fakeBackground)).thenReturn(Color.Red.value.toLong())
        whenever(mockReflectionUtils.getShape(fakeBackground)).thenReturn(shape)
        stubLayoutChildren(fakeNode) { layoutChildren }
        return fakeNode
    }

    private fun pixelDecomposer(rasterizer: ComposeHostCaptureRasterizer) = GranularComposeDecomposer(
        semanticsUtils = mockSemanticsUtils,
        reflectionUtils = mockReflectionUtils,
        isIncompatible = fakeIsIncompatible,
        hostRasterizer = rasterizer
    )

    private fun restrictedNode(
        kind: RestrictedKind,
        boundsInRoot: ComposeRect = ComposeRect(10f, 20f, 40f, 60f)
    ): SemanticsNode {
        val fakeNode = node(input = kind == RestrictedKind.INPUT, boundsInRoot = boundsInRoot)
        when (kind) {
            RestrictedKind.HIDDEN -> whenever(mockSemanticsUtils.isNodeHidden(fakeNode)).thenReturn(true)
            RestrictedKind.INPUT -> Unit
            RestrictedKind.INTEROP -> whenever(mockReflectionUtils.getInteropView(fakeNode)).thenReturn(mock())
        }
        return fakeNode
    }

    private fun drawingEffectNode(
        child: SemanticsNode = node(),
        modifier: Modifier = Modifier.drawBehind {
        }
    ): SemanticsNode {
        // A node with its own drawing effect commonly has children too (e.g. a Card wrapping
        // content) - non-empty here specifically to prove capture doesn't depend on childlessness.
        val fakeNode = node(children = listOf(child))
        installModifier(fakeNode, modifier)
        return fakeNode
    }

    private fun installModifier(node: SemanticsNode, modifier: Modifier) {
        val infos = modifier.foldIn(mutableListOf<ModifierInfo>()) { list, element ->
            list.apply { add(mock { on { this.modifier } doReturn element }) }
        }
        whenever(node.layoutInfo.getModifierInfo()).thenReturn(infos)
    }

    private class FakeComposeHostCaptureRasterizer(
        private val bitmapsToReturn: (regions: List<Rect>) -> List<Bitmap?> = { regions ->
            regions.map { region ->
                mock {
                    on { width } doReturn region.width()
                    on { height } doReturn region.height()
                }
            }
        }
    ) : ComposeHostCaptureRasterizer {
        var callCount = 0
        var lastRegions: List<Rect> = emptyList()

        override fun captureRegions(
            hostView: View,
            regions: List<Rect>,
            internalLogger: InternalLogger,
            shouldContinue: () -> Boolean
        ): List<Bitmap?> {
            callCount++
            lastRegions = regions
            return bitmapsToReturn(regions)
        }
    }

    enum class RestrictedKind {
        HIDDEN,
        INPUT,
        INTEROP
    }

    private companion object {
        const val MIN_CULLING_SIBLINGS = 32
        const val CAPTURE_UNAVAILABLE_LABEL = "Content"
    }
}
