/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import androidx.compose.animation.core.AnimationState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.InspectableValue
import androidx.compose.ui.platform.ValueElement
import androidx.compose.ui.semantics.AccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.MultiParagraph
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.IMAGE_DIMEN_CONSIDERED_PII_IN_DP
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.compose.internal.data.BitmapInfo
import com.datadog.android.sessionreplay.compose.internal.mappers.semantics.TextLayoutInfo
import com.datadog.android.sessionreplay.compose.internal.utils.SemanticsUtils.Companion.COLOR_UNSPECIFIED
import com.datadog.android.sessionreplay.compose.test.elmyr.SessionReplayComposeForgeConfigurator
import com.datadog.android.sessionreplay.internal.composition.CompositionSourceImageResources
import com.datadog.android.sessionreplay.model.MobileSegment
import com.datadog.android.sessionreplay.utils.GlobalBounds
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
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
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
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.stream.Stream
import kotlin.math.ceil

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(SessionReplayComposeForgeConfigurator::class)
internal class SemanticsUtilsTest {
    private val fakeImageModifiers = emptyList<ModifierInfo>()

    private fun resolveImage(): BitmapInfo? = testedSemanticsUtils.resolveCompositionPainter(
        mockSemanticsNode,
        fakeImageModifiers,
        null,
        mockInternalLogger,
        null,
        { true }
    ) { true }

    private lateinit var testedSemanticsUtils: SemanticsUtils

    @Mock
    private lateinit var mockReflectionUtils: ReflectionUtils

    @Mock
    private lateinit var mockPainterSnapshotResolver: PainterSnapshotResolver

    private lateinit var fakeAlpha8ContentScale: ContentScale

    private lateinit var fakeAlpha8Alignment: Alignment

    @Mock
    private lateinit var mockInternalLogger: InternalLogger

    @Mock
    private lateinit var mockView: View

    @Mock
    private lateinit var mockSemanticsNode: SemanticsNode

    @Mock
    private lateinit var mockLayoutInfo: LayoutInfo

    @Mock
    private lateinit var mockModifierInfo: ModifierInfo

    @Mock
    private lateinit var mockCoordinates: LayoutCoordinates

    @Mock
    private lateinit var mockApplicationContext: Context

    @Mock
    private lateinit var mockOnDraw: Any

    @Mock
    private lateinit var mockCheckCache: Any

    @Mock
    private lateinit var mockModifier: Modifier

    private var fakeOffset: Offset = Offset(0f, 0f)

    @FloatForgery(min = 1f, max = 10f)
    private var fakeDensity: Float = 0f

    @Mock
    private lateinit var mockConfig: SemanticsConfiguration

    @BeforeEach
    fun `set up`(forge: Forge) {
        testedSemanticsUtils = SemanticsUtils(
            reflectionUtils = mockReflectionUtils,
            painterSnapshotResolver = mockPainterSnapshotResolver
        )
        whenever(mockSemanticsNode.layoutInfo) doReturn mockLayoutInfo
        whenever(mockLayoutInfo.coordinates) doReturn mock<LayoutCoordinates>()
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockModifierInfo)
        whenever(mockModifierInfo.modifier) doReturn mockModifier
        whenever(mockLayoutInfo.density) doReturn Density(fakeDensity)
        whenever(mockSemanticsNode.config) doReturn mockConfig
        whenever(mockReflectionUtils.isDrawBehindElementClass(mockModifier)) doReturn true
        whenever(mockReflectionUtils.getOnDraw(mockModifier)) doReturn mockOnDraw
        whenever(mockReflectionUtils.getCheckCache(mockOnDraw)) doReturn mockCheckCache
        whenever(mockReflectionUtils.getPainterModifierInfo(mockSemanticsNode)) doReturn mockModifierInfo
        fakeOffset = Offset(x = forge.aFloat(), y = forge.aFloat())
    }

    private data class TextLayoutTestData(
        val fakeText: AnnotatedString,
        val fakeColorValue: ULong,
        val fakeFontSize: Float,
        val fakeFontFamily: FontFamily,
        val fakeTextAlign: TextAlign,
        val textLayoutResult: TextLayoutResult
    )

    private fun setupTextLayoutMocks(forge: Forge): TextLayoutTestData {
        val fakeText = AnnotatedString(forge.aString())
        val fakeColorValue = forge.aLong().toULong()
        val fakeFontSize = forge.aFloat()
        val fakeFontFamily = forge.anElementFrom(
            FontFamily.Serif,
            FontFamily.SansSerif,
            FontFamily.Cursive,
            FontFamily.Monospace,
            FontFamily.Default
        )
        val fakeTextAlign = forge.anElementFrom(TextAlign.values())
        val mockResult = mock<AccessibilityAction<(MutableList<TextLayoutResult>) -> Boolean>>()
        val mockAction = mock<(MutableList<TextLayoutResult>) -> Boolean>()
        val textLayoutResult = mock<TextLayoutResult>()
        val textLayoutResults = mutableListOf<TextLayoutResult>()
        val mockTextLayoutInput = mock<TextLayoutInput>()
        val mockTextStyle = mock<TextStyle>()

        whenever(mockConfig.getOrNull(SemanticsActions.GetTextLayoutResult)) doReturn mockResult
        whenever(mockResult.action) doReturn mockAction
        whenever(textLayoutResult.layoutInput) doReturn mockTextLayoutInput
        doAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            (invocation.arguments[0] as MutableList<TextLayoutResult>).add(textLayoutResult)
            true
        }.whenever(mockAction).invoke(textLayoutResults)
        whenever(mockTextLayoutInput.style) doReturn mockTextStyle
        whenever(mockTextLayoutInput.text) doReturn fakeText
        whenever(mockTextStyle.color) doReturn Color(fakeColorValue)
        whenever(mockTextStyle.textAlign) doReturn fakeTextAlign
        whenever(mockTextStyle.fontSize) doReturn TextUnit(fakeFontSize, TextUnitType.Sp)
        whenever(mockTextStyle.fontFamily) doReturn fakeFontFamily

        return TextLayoutTestData(
            fakeText = fakeText,
            fakeColorValue = fakeColorValue,
            fakeFontSize = fakeFontSize,
            fakeFontFamily = fakeFontFamily,
            fakeTextAlign = fakeTextAlign,
            textLayoutResult = textLayoutResult
        )
    }

    @Test
    fun `M find unmerged semantics through public root W findRootSemanticsNode`() {
        val root = mock<View>(extraInterfaces = arrayOf(RootForTest::class))
        val owner = mock<SemanticsOwner>()
        whenever((root as RootForTest).semanticsOwner).thenReturn(owner)
        whenever(owner.unmergedRootSemanticsNode).thenReturn(mockSemanticsNode)
        val host = mock<ViewGroup>()
        whenever(host.childCount).thenReturn(2)
        whenever(host.getChildAt(0)).thenReturn(mockView)
        whenever(host.getChildAt(1)).thenReturn(root)

        assertThat(testedSemanticsUtils.findComposeRootView(root)).isSameAs(root)
        assertThat(testedSemanticsUtils.findComposeRootView(host)).isSameAs(root)
        assertThat(testedSemanticsUtils.findComposeRootView(mockView)).isNull()
        assertThat(testedSemanticsUtils.findRootSemanticsNode(root)).isSameAs(mockSemanticsNode)
        assertThat(testedSemanticsUtils.findRootSemanticsNode(host)).isSameAs(mockSemanticsNode)
        assertThat(testedSemanticsUtils.findRootSemanticsNode(mockView)).isNull()
    }

    @Test
    fun `M return shape W resolveBackgroundShape`() {
        // Given
        val mockShape = mock<Shape>()
        whenever(mockReflectionUtils.isBackgroundElement(mockModifier)) doReturn true
        whenever(mockReflectionUtils.getShape(mockModifier)) doReturn mockShape

        // When
        val result = testedSemanticsUtils.resolveBackgroundShape(mockSemanticsNode)

        // Then
        assertThat(result).isEqualTo(mockShape)
    }

    @Test
    fun `M return null W resolveBackgroundShape { no background modifier }`() {
        // Given
        whenever(mockLayoutInfo.getModifierInfo()) doReturn emptyList()

        // When
        val result = testedSemanticsUtils.resolveBackgroundShape(mockSemanticsNode)

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return topmost shape W resolveBackgroundShape { stacked backgrounds }`() {
        // Given — mirrors the resolveBackgroundColor stacked-background test: the last modifier
        // (topmost visible layer) governs both colour and shape.
        val bottomShape = mock<Shape>()
        val topShape = mock<Shape>()
        val bottomBackground = backgroundModifierStub(color = 0xFF0000FFL, brush = null)
        val topBackground = backgroundModifierStub(color = 0x0000FFFFL, brush = null)
        whenever(mockReflectionUtils.getShape(bottomBackground.modifier)) doReturn bottomShape
        whenever(mockReflectionUtils.getShape(topBackground.modifier)) doReturn topShape
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(bottomBackground, topBackground)

        // When
        val result = testedSemanticsUtils.resolveBackgroundShape(mockSemanticsNode)

        // Then
        assertThat(result).isEqualTo(topShape)
    }

    @Test
    fun `M return check path W resolveCheckPath`(
        @Mock mockPath: Path
    ) {
        // Given
        whenever(mockReflectionUtils.getCheckPath(mockCheckCache)) doReturn mockPath

        // When
        val result = testedSemanticsUtils.resolveCheckPath(mockSemanticsNode)

        // Then
        assertThat(result).isEqualTo(mockPath)
    }

    @Test
    fun `M return checkbox fill color W resolveCheckboxFillColor`(
        @IntForgery fakeColorValue: Int
    ) {
        // Given
        val fakeColor = Color(fakeColorValue)
        val mockAnimationState = mock<AnimationState<*, *>>()
        whenever(mockReflectionUtils.getBoxColor(mockOnDraw)) doReturn mockAnimationState
        whenever(mockAnimationState.value).thenReturn(fakeColor)

        // When
        val result = testedSemanticsUtils.resolveCheckboxFillColor(mockSemanticsNode)

        // Then
        assertThat(result).isEqualTo(fakeColor.value.toLong())
    }

    @Test
    fun `M return radio button fill color W resolveRadioButtonColor`(
        @IntForgery fakeColorValue: Int
    ) {
        // Given
        val fakeColor = Color(fakeColorValue)
        val mockAnimationState = mock<AnimationState<*, *>>()
        whenever(mockReflectionUtils.getRadioColor(mockOnDraw)) doReturn mockAnimationState
        whenever(mockAnimationState.value).thenReturn(fakeColor)

        // When
        val result = testedSemanticsUtils.resolveRadioButtonColor(mockSemanticsNode)

        // Then
        assertThat(result).isEqualTo(fakeColor.value.toLong())
    }

    @Test
    fun `M return checkmark color W resolveCheckmarkColor`(
        @IntForgery fakeColorValue: Int
    ) {
        // Given
        val fakeColor = Color(fakeColorValue)
        val mockAnimationState = mock<AnimationState<*, *>>()
        whenever(mockReflectionUtils.getCheckColor(mockOnDraw)) doReturn mockAnimationState
        whenever(mockAnimationState.value).thenReturn(fakeColor)

        // When
        val result = testedSemanticsUtils.resolveCheckmarkColor(mockSemanticsNode)

        // Then
        assertThat(result).isEqualTo(fakeColor.value.toLong())
    }

    @Test
    fun `M return border color W resolveBorderColor`(
        @IntForgery fakeColorValue: Int
    ) {
        // Given
        val fakeColor = Color(fakeColorValue)
        val mockAnimationState = mock<AnimationState<*, *>>()
        whenever(mockReflectionUtils.getBorderColor(mockOnDraw)) doReturn mockAnimationState
        whenever(mockAnimationState.value).thenReturn(fakeColor)

        // When
        val result = testedSemanticsUtils.resolveBorderColor(mockSemanticsNode)

        // Then
        assertThat(result).isEqualTo(fakeColor.value.toLong())
    }

    @Test
    fun `M register memory callbacks of the painter snapshot resolver W registerMemoryCallbacks()`() {
        // When
        testedSemanticsUtils.registerMemoryCallbacks(mockApplicationContext, mockInternalLogger)

        // Then
        verify(mockPainterSnapshotResolver).registerMemoryCallbacks(mockApplicationContext, mockInternalLogger)
    }

    @Test
    fun `M return painter node bounds W resolvePainterBounds`(
        @Forgery fakeWindowOffset: ComposeWindowOffset,
        @FloatForgery(min = 0f, max = 1000f) fakeX: Float,
        @FloatForgery(min = 0f, max = 1000f) fakeY: Float,
        @IntForgery(min = 1, max = 500) fakeWidth: Int,
        @IntForgery(min = 1, max = 500) fakeHeight: Int
    ) {
        // Given
        whenever(mockReflectionUtils.getPainterCoordinates(mockSemanticsNode)) doReturn mockCoordinates
        whenever(mockCoordinates.localToRoot(Offset.Zero)) doReturn Offset(fakeX, fakeY)
        whenever(mockCoordinates.size) doReturn IntSize(fakeWidth, fakeHeight)

        // When
        val result = testedSemanticsUtils.resolvePainterBounds(mockSemanticsNode, fakeWindowOffset)

        // Then
        assertThat(result).isEqualTo(
            GlobalBounds(
                x = (fakeX / fakeDensity).toLong() + fakeWindowOffset.xDp,
                y = (fakeY / fakeDensity).toLong() + fakeWindowOffset.yDp,
                width = (fakeWidth / fakeDensity).toLong(),
                height = (fakeHeight / fakeDensity).toLong()
            )
        )
    }

    @Test
    fun `M return null W resolvePainterBounds { no painter coordinates }`() {
        // Given
        whenever(mockReflectionUtils.getPainterCoordinates(mockSemanticsNode)) doReturn null

        // When
        val result = testedSemanticsUtils.resolvePainterBounds(mockSemanticsNode)

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return null W resolvePainterBounds { coordinates cannot be resolved }`(
        @StringForgery fakeMessage: String
    ) {
        // Given
        whenever(mockReflectionUtils.getPainterCoordinates(mockSemanticsNode)) doReturn mockCoordinates
        whenever(mockCoordinates.localToRoot(Offset.Zero)).thenThrow(IllegalStateException(fakeMessage))

        // When
        val result = testedSemanticsUtils.resolvePainterBounds(mockSemanticsNode)

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M preserve integral bottom edge W resolveModifierBounds {fractional dp origin and size}`() {
        val coordinates: LayoutCoordinates = mock()
        whenever(mockModifierInfo.coordinates).thenReturn(coordinates)
        whenever(coordinates.isAttached).thenReturn(true)
        whenever(coordinates.localToRoot(Offset.Zero)).thenReturn(Offset(0f, 119f))
        whenever(coordinates.size).thenReturn(IntSize(900, 229))
        whenever(mockLayoutInfo.density).thenReturn(Density(3f))

        val result = testedSemanticsUtils.resolveModifierBounds(
            mockSemanticsNode,
            mockModifierInfo,
            ComposeWindowOffset.NONE
        )

        assertThat(result).isEqualTo(GlobalBounds(0, 39, 300, 77))
    }

    @Test
    fun `M return inner bounds W resolveInnerBounds`() {
        // Given
        val coordinates = mock<LayoutCoordinates>()
        whenever(mockLayoutInfo.coordinates).thenReturn(coordinates)
        whenever(coordinates.isAttached).thenReturn(true)
        whenever(coordinates.size).thenReturn(IntSize(180, 75))
        whenever(mockSemanticsNode.positionInRoot) doReturn fakeOffset

        // When
        val result = testedSemanticsUtils.resolveInnerBounds(mockSemanticsNode)
        val expected = GlobalBounds(
            x = (fakeOffset.x / fakeDensity).toLong(),
            y = (fakeOffset.y / fakeDensity).toLong(),
            width = (180 / fakeDensity).toLong(),
            height = (75 / fakeDensity).toLong()
        )

        // Then
        assertThat(result).isEqualTo(expected)
    }

    @Test
    fun `M retain visible fallback W resolveInnerBounds {detached public coordinates}`() {
        val coordinates = mock<LayoutCoordinates>()
        whenever(mockLayoutInfo.coordinates).thenReturn(coordinates)
        whenever(coordinates.isAttached).thenReturn(false)
        whenever(mockSemanticsNode.positionInRoot).thenReturn(Offset(20f, 40f))
        whenever(mockSemanticsNode.boundsInRoot).thenReturn(Rect(20f, 40f, 100f, 70f))
        whenever(mockLayoutInfo.density).thenReturn(Density(2f))

        assertThat(testedSemanticsUtils.resolveInnerBounds(mockSemanticsNode))
            .isEqualTo(GlobalBounds(10, 20, 40, 15))
        verify(coordinates, never()).size
    }

    @Test
    fun `M preserve layout size separately from viewport W resolveUnclippedBounds() { scrolling }`() {
        // Given
        whenever(mockLayoutInfo.density).thenReturn(Density(2f))
        whenever(mockSemanticsNode.positionInRoot).thenReturn(Offset(40f, -80f))
        whenever(mockSemanticsNode.size).thenReturn(IntSize(192, 192))
        whenever(mockSemanticsNode.boundsInRoot).thenReturn(Rect(40f, 0f, 232f, 112f))
        val fakeWindowOffset = ComposeWindowOffset(20, 20, 10, 10)

        // When
        val fakeLayoutBounds = testedSemanticsUtils.resolveUnclippedBounds(mockSemanticsNode, fakeWindowOffset)
        val fakeVisibleBounds = testedSemanticsUtils.resolveVisibleBounds(mockSemanticsNode, fakeWindowOffset)

        // Then
        assertThat(fakeLayoutBounds).isEqualTo(GlobalBounds(30, -30, 96, 96))
        assertThat(fakeVisibleBounds).isEqualTo(GlobalBounds(30, 10, 96, 56))
    }

    @Test
    fun `M preserve measured text content position W resolveTextBounds { padded semantics and window offset }`() {
        // Given: the semantics rectangle includes 8dp padding around a 77dp by 16dp label.
        val coordinates: LayoutCoordinates = mock()
        whenever(mockLayoutInfo.coordinates).thenReturn(coordinates)
        whenever(mockLayoutInfo.density).thenReturn(Density(2f))
        whenever(coordinates.isAttached).thenReturn(true)
        whenever(coordinates.localToRoot(Offset.Zero)).thenReturn(Offset(48f, 1192f))
        whenever(coordinates.size).thenReturn(IntSize(154, 32))
        whenever(mockSemanticsNode.positionInRoot).thenReturn(Offset(32f, 1176f))
        whenever(mockSemanticsNode.size).thenReturn(IntSize(186, 64))
        val windowOffset = ComposeWindowOffset(20, 40, 10, 20)

        // When
        val result = testedSemanticsUtils.resolveTextBounds(mockSemanticsNode, windowOffset)

        // Then: use the actual text position, without applying the outer padding a second time.
        assertThat(result).isEqualTo(GlobalBounds(34, 616, 77, 16))
    }

    @Test
    fun `M skip detached text coordinates W resolveTextBounds`() {
        // Given
        val coordinates: LayoutCoordinates = mock()
        whenever(mockLayoutInfo.coordinates).thenReturn(coordinates)
        whenever(coordinates.isAttached).thenReturn(false)

        // When
        val result = testedSemanticsUtils.resolveTextBounds(mockSemanticsNode, ComposeWindowOffset.NONE)

        // Then
        assertThat(result).isNull()
        verify(coordinates, never()).localToRoot(Offset.Zero)
    }

    @Test
    fun `M exclude outer padding W resolvePainterBounds() { semantics outside painter }`() {
        // Given
        val stubCoordinates: LayoutCoordinates = mock()
        whenever(mockModifierInfo.coordinates).thenReturn(stubCoordinates)
        whenever(mockReflectionUtils.isImagePainterModifier(mockModifier)).thenReturn(true)
        whenever(stubCoordinates.isAttached).thenReturn(true)
        whenever(stubCoordinates.localToRoot(Offset.Zero)).thenReturn(Offset(64f, -64f))
        whenever(stubCoordinates.size).thenReturn(IntSize(320, 320))
        whenever(mockLayoutInfo.density).thenReturn(Density(2f))
        val fakeWindowOffset = ComposeWindowOffset(20, 20, 10, 10)

        // When
        val result = testedSemanticsUtils.resolvePainterBounds(
            mockSemanticsNode,
            listOf(mockModifierInfo),
            fakeWindowOffset
        )

        // Then
        assertThat(result).isEqualTo(GlobalBounds(42, -22, 160, 160))
    }

    @Test
    fun `M fall back to layout bounds W resolvePainterBounds() { missing or detached painter }`() {
        // Given
        whenever(mockLayoutInfo.density).thenReturn(Density(2f))
        whenever(mockSemanticsNode.positionInRoot).thenReturn(Offset(0f, -128f))
        whenever(mockSemanticsNode.size).thenReturn(IntSize(448, 448))
        val stubCoordinates: LayoutCoordinates = mock()
        whenever(mockModifierInfo.coordinates).thenReturn(stubCoordinates)

        // When
        val missing = testedSemanticsUtils.resolvePainterBounds(
            mockSemanticsNode,
            listOf(mockModifierInfo),
            ComposeWindowOffset.NONE
        )
        whenever(mockReflectionUtils.isImagePainterModifier(mockModifier)).thenReturn(true)
        val detached = testedSemanticsUtils.resolvePainterBounds(
            mockSemanticsNode,
            listOf(mockModifierInfo),
            ComposeWindowOffset.NONE
        )

        // Then
        assertThat(missing).isEqualTo(GlobalBounds(0, -64, 224, 224))
        assertThat(detached).isEqualTo(missing)
        verify(stubCoordinates, never()).localToRoot(Offset.Zero)
    }

    @Test
    fun `M add window offset to inner bounds W resolveInnerBounds { non-zero windowOffset }`(
        @Forgery fakeWindowOffset: ComposeWindowOffset
    ) {
        // Given — RUM-16362: the host view's screen offset must be baked into bounds at the point
        // they're resolved, so it stays attached to the same wireframe instance that async
        // resource resolution later mutates (e.g. ImageWireframe.resourceId).
        val coordinates = mock<LayoutCoordinates>()
        whenever(mockLayoutInfo.coordinates).thenReturn(coordinates)
        whenever(coordinates.isAttached).thenReturn(true)
        whenever(coordinates.size).thenReturn(IntSize(180, 75))
        whenever(mockSemanticsNode.positionInRoot) doReturn fakeOffset

        // When
        val result = testedSemanticsUtils.resolveInnerBounds(mockSemanticsNode, fakeWindowOffset)
        val expected = GlobalBounds(
            x = (fakeOffset.x / fakeDensity).toLong() + fakeWindowOffset.xDp,
            y = (fakeOffset.y / fakeDensity).toLong() + fakeWindowOffset.yDp,
            width = (180 / fakeDensity).toLong(),
            height = (75 / fakeDensity).toLong()
        )

        // Then
        assertThat(result).isEqualTo(expected)
    }

    @Test
    fun `M return corner radius W resolveCornerRadius`(
        @Forgery fakeBounds: GlobalBounds,
        @IntForgery fakeCornerSizeValue: Int
    ) {
        // Given
        val mockShape = mock<RoundedCornerShape>()
        val fakeDensity = Density(fakeDensity)
        val fakeCornerSize = CornerSize(fakeCornerSizeValue.dp)
        whenever(mockShape.topStart) doReturn fakeCornerSize

        // When
        val size = Size(
            fakeBounds.width.toFloat() * fakeDensity.density,
            fakeBounds.height.toFloat() * fakeDensity.density
        )
        val expected = fakeCornerSize.toPx(size, fakeDensity) / fakeDensity.density
        val result = testedSemanticsUtils.resolveCornerRadius(mockShape, fakeBounds, fakeDensity)

        // Then
        assertThat(result).isEqualTo(expected)
    }

    @Test
    fun `M return color W resolveBackgroundColor`(
        @LongForgery(min = 17L) fakeColorValue: Long
    ) {
        // Given — min = 17L avoids Color.Unspecified (16L) which would trigger the brush fallback.
        // alpha = null → applyAlphaToColor is a no-op; raw color value must come back unchanged.
        whenever(mockReflectionUtils.isBackgroundElement(mockModifier)) doReturn true
        whenever(mockReflectionUtils.getColor(mockModifier)) doReturn fakeColorValue
        whenever(mockReflectionUtils.getAlpha(mockModifier)) doReturn null

        // When
        val result = testedSemanticsUtils.resolveBackgroundColor(mockSemanticsNode)

        // Then
        assertThat(result).isEqualTo(fakeColorValue)
    }

    @Test
    fun `M return topmost background color W resolveBackgroundColor { stacked backgrounds }`(
        @LongForgery(min = 17L) bottomColorValue: Long,
        @LongForgery(min = 17L) topColorValue: Long
    ) {
        // Given — two stacked backgrounds; the last modifier is the topmost visible layer and its
        // color must drive parentContentColor, not the first (bottom) layer.
        val bottomBackground = backgroundModifierStub(color = bottomColorValue, brush = null)
        val topBackground = backgroundModifierStub(color = topColorValue, brush = null)
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(bottomBackground, topBackground)

        // When
        val result = testedSemanticsUtils.resolveBackgroundColor(mockSemanticsNode)

        // Then
        assertThat(result).isEqualTo(topColorValue)
    }

    @Test
    fun `M return null W resolveBackgroundColor { no background modifier }`() {
        // Given
        whenever(mockLayoutInfo.getModifierInfo()) doReturn emptyList()

        // When
        val result = testedSemanticsUtils.resolveBackgroundColor(mockSemanticsNode)

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M fall back to brush first stop W resolveBackgroundColor { gradient brush }`() {
        // Given
        val firstStop = Color.Red
        val secondStop = Color.Blue
        val mockBrush = mock<Brush>()
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = COLOR_UNSPECIFIED,
            brush = mockBrush
        )
        whenever(mockReflectionUtils.getBrushColors(mockBrush)) doReturn listOf(firstStop, secondStop)
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)

        // When
        val result = testedSemanticsUtils.resolveBackgroundColor(mockSemanticsNode)

        // Then
        assertThat(result).isEqualTo(firstStop.value.toLong())
    }

    @Test
    fun `M return null W resolveBackgroundColor { unspecified color and no brush }`() {
        // Given
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = COLOR_UNSPECIFIED,
            brush = null
        )
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)

        // When
        val result = testedSemanticsUtils.resolveBackgroundColor(mockSemanticsNode)

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return null W resolveBackgroundColor { unknown brush type }`() {
        // Given
        val mockBrush = mock<Brush>()
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = COLOR_UNSPECIFIED,
            brush = mockBrush
        )
        whenever(mockReflectionUtils.getBrushColors(mockBrush)) doReturn null
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)

        // When
        val result = testedSemanticsUtils.resolveBackgroundColor(mockSemanticsNode)

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M prefer color over brush W resolveBackgroundColor { both color and brush set }`(
        @LongForgery(min = 17L) explicitColorValue: Long
    ) {
        // Given — when BackgroundElement.color is explicitly set (not Unspecified) we must use
        // it, even if some future Compose version starts setting brush in parallel.
        val mockBrush = mock<Brush>()
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = explicitColorValue,
            brush = mockBrush
        )
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)

        // When
        val result = testedSemanticsUtils.resolveBackgroundColor(mockSemanticsNode)

        // Then
        assertThat(result).isEqualTo(explicitColorValue)
        verify(mockReflectionUtils, never()).getBrushColors(any())
    }

    @Test
    fun `M fall back to brush W resolveBackgroundColor { null color and brush set }`() {
        // Given — getColor returns null (field inaccessible via reflection). This is distinct
        // from Color.Unspecified (16L): both trigger the brush fallback, but the null path
        // exercises a different branch in resolveBackgroundElementColor.
        val firstStop = Color.Cyan
        val mockBrush = mock<Brush>()
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = null,
            brush = mockBrush
        )
        whenever(mockReflectionUtils.getBrushColors(mockBrush)) doReturn listOf(firstStop)
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)

        // When
        val result = testedSemanticsUtils.resolveBackgroundColor(mockSemanticsNode)

        // Then
        assertThat(result).isEqualTo(firstStop.value.toLong())
    }

    @Test
    fun `M return null W resolveBackgroundColor { null color and no brush }`() {
        // Given
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = null,
            brush = null
        )
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)

        // When
        val result = testedSemanticsUtils.resolveBackgroundColor(mockSemanticsNode)

        // Then
        assertThat(result).isNull()
    }

    @ParameterizedTest
    @CsvSource("1, false", "2, false", "1, true", "2, true")
    fun `M rasterize only overflowing layouts W resolveTextLayoutInfo { single or multiline text }`(
        lineCount: Int,
        hasVisualOverflow: Boolean,
        forge: Forge
    ) {
        // Given: the player wraps fitting text itself, but cannot reproduce a measured clip or ellipsis.
        val data = setupTextLayoutMocks(forge)
        whenever(data.textLayoutResult.lineCount) doReturn lineCount
        whenever(data.textLayoutResult.hasVisualOverflow) doReturn hasVisualOverflow

        // When
        val result = testedSemanticsUtils.resolveTextLayoutInfo(mockSemanticsNode, mockInternalLogger)

        // Then
        assertThat(result?.requiresPixelCapture).isEqualTo(hasVisualOverflow)
    }

    @ParameterizedTest
    @MethodSource("textStyles")
    fun `M rasterize only unsupported styling W resolveTextLayoutInfo`(
        style: TextStyle,
        expectsPixels: Boolean,
        forge: Forge
    ) {
        // Given
        val data = setupTextLayoutMocks(forge)
        whenever(data.textLayoutResult.layoutInput.style) doReturn style

        // When
        val result = testedSemanticsUtils.resolveTextLayoutInfo(mockSemanticsNode, mockInternalLogger)

        // Then
        assertThat(result?.requiresPixelCapture).isEqualTo(expectsPixels)
    }

    @Test
    fun `M skip action W resolveTextLayoutInfo {fitting measured plain text}`(forge: Forge) {
        // Given
        val data = setupTextLayoutMocks(forge)
        val stubCache: ComposeTextCaptureCache = mock()
        val fakeState = ComposeTextCaptureCache.State(Any(), 1L, 2L)
        val style = TextStyle(color = Color.Red, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        val measured = MeasuredTextLayout("Measured text", style)
        whenever(mockReflectionUtils.isTextStringSimpleElement(mockModifier)) doReturn true
        whenever(stubCache.state(any(), any())) doReturn fakeState
        whenever(stubCache.measuredLayout(fakeState)) doReturn measured
        whenever(mockReflectionUtils.getColorProducerColor(mockModifier)) doReturn Color.Blue
        testedSemanticsUtils = SemanticsUtils(reflectionUtils = mockReflectionUtils, textCaptureCache = stubCache)

        // When
        val result = testedSemanticsUtils.resolveTextLayoutInfo(mockSemanticsNode, mockInternalLogger)

        // Then
        assertThat(result).isEqualTo(
            TextLayoutInfo(
                "Measured text",
                Color.Blue.value,
                17L,
                null,
                textAlign = style.textAlign,
                requiresPixelCapture = true,
                sourceText = "Measured text"
            )
        )
        verify(stubCache).put(mockSemanticsNode.id, fakeState, mockModifier, requireNotNull(result))
        verify(data.textLayoutResult, never()).layoutInput
    }

    @Test
    fun `M use existing action W resolveTextLayoutInfo {measured layout unsupported}`(forge: Forge) {
        // Given
        val data = setupTextLayoutMocks(forge)
        val stubCache: ComposeTextCaptureCache = mock()
        val fakeState = ComposeTextCaptureCache.State(Any(), 1L, 2L)
        whenever(mockReflectionUtils.isTextStringSimpleElement(mockModifier)) doReturn true
        whenever(stubCache.state(any(), any())) doReturn fakeState
        testedSemanticsUtils = SemanticsUtils(reflectionUtils = mockReflectionUtils, textCaptureCache = stubCache)

        // When
        val result = testedSemanticsUtils.resolveTextLayoutInfo(mockSemanticsNode, mockInternalLogger)

        // Then
        assertThat(result?.text).isEqualTo(data.fakeText.text)
        verify(stubCache).measuredLayout(fakeState)
        verify(data.textLayoutResult).layoutInput
    }

    @Test
    fun `M return TextLayoutInfo W resolveTextLayoutInfo modifier color is null`(forge: Forge) {
        // Given
        val testData = setupTextLayoutMocks(forge)

        // When
        val result = requireNotNull(testedSemanticsUtils.resolveTextLayoutInfo(mockSemanticsNode, mockInternalLogger))

        // Then
        val expected = TextLayoutInfo(
            text = resolveAnnotatedString(testData.fakeText),
            color = testData.fakeColorValue,
            textAlign = testData.fakeTextAlign,
            fontSize = testData.fakeFontSize.toLong(),
            fontFamily = testData.fakeFontFamily,
            sourceText = testData.fakeText.text
        )
        assertThat(result).isEqualTo(expected)
    }

    @Test
    fun `M return TextLayoutInfo W resolveTextLayoutInfo modifier color is not null`(forge: Forge) {
        // Given
        val testData = setupTextLayoutMocks(forge)
        val fakeModifierColorValue = forge.aLong().toULong()
        whenever(mockReflectionUtils.isTextStringSimpleElement(mockModifier)) doReturn true
        whenever(mockReflectionUtils.getColorProducerColor(mockModifier)) doReturn Color(
            fakeModifierColorValue
        )

        // When
        val result = requireNotNull(testedSemanticsUtils.resolveTextLayoutInfo(mockSemanticsNode, mockInternalLogger))

        // Then
        val expected = TextLayoutInfo(
            text = resolveAnnotatedString(testData.fakeText),
            color = fakeModifierColorValue,
            textAlign = testData.fakeTextAlign,
            fontSize = testData.fakeFontSize.toLong(),
            fontFamily = testData.fakeFontFamily,
            sourceText = testData.fakeText.text
        )
        assertThat(result).isEqualTo(expected)
    }

    @Test
    fun `M return TextLayoutInfo W resolveTextLayoutInfo with text overflow`(forge: Forge) {
        // Given
        val testData = setupTextLayoutMocks(forge)
        val fakeCapturedText = forge.aString()
        val fakeModifierColorValue = forge.aLong().toULong()
        val mockMultiParagraph = mock<MultiParagraph>()
        whenever(testData.textLayoutResult.didOverflowHeight) doReturn true
        whenever(testData.textLayoutResult.multiParagraph) doReturn mockMultiParagraph
        whenever(mockReflectionUtils.isTextStringSimpleElement(mockModifier)) doReturn true
        whenever(mockReflectionUtils.getColorProducerColor(mockModifier)) doReturn Color(
            fakeModifierColorValue
        )
        whenever(mockReflectionUtils.getMultiParagraphCapturedText(mockMultiParagraph)) doReturn fakeCapturedText

        // When
        val result = requireNotNull(testedSemanticsUtils.resolveTextLayoutInfo(mockSemanticsNode, mockInternalLogger))

        // Then
        val expected = TextLayoutInfo(
            text = fakeCapturedText,
            color = fakeModifierColorValue,
            textAlign = testData.fakeTextAlign,
            fontSize = testData.fakeFontSize.toLong(),
            fontFamily = testData.fakeFontFamily,
            sourceText = testData.fakeText.text
        )
        assertThat(result).isEqualTo(expected)
    }

    @Test
    fun `M use default font size W resolveTextLayoutInfo {fontSize is Unspecified}`(forge: Forge) {
        // Given
        val testData = setupTextLayoutMocks(forge)
        whenever(testData.textLayoutResult.layoutInput.style.fontSize) doReturn TextUnit.Unspecified

        // When
        val result = requireNotNull(testedSemanticsUtils.resolveTextLayoutInfo(mockSemanticsNode, mockInternalLogger))

        // Then
        assertThat(result.fontSize).isEqualTo(SemanticsUtils.DEFAULT_FONT_SIZE_SP)
    }

    @Test
    fun `M use specified font size W resolveTextLayoutInfo {fontSize is valid Sp}`(forge: Forge) {
        // Given
        val fakeFontSizeSp = forge.aFloat(min = 1f, max = 500f)
        val testData = setupTextLayoutMocks(forge)
        whenever(testData.textLayoutResult.layoutInput.style.fontSize) doReturn
            TextUnit(fakeFontSizeSp, TextUnitType.Sp)

        // When
        val result = requireNotNull(testedSemanticsUtils.resolveTextLayoutInfo(mockSemanticsNode, mockInternalLogger))

        // Then
        assertThat(result.fontSize).isEqualTo(fakeFontSizeSp.toLong())
    }

    @Test
    fun `M return backgroundInfo W resolveBackgroundInfo`(
        forge: Forge,
        @LongForgery(min = 17L) fakeColorValue: Long,
        @IntForgery fakeCornerSizeValue: Int
    ) {
        // Given
        val leftPos = forge.aSmallInt()
        val rightPos = forge.anInt(leftPos + MIN_VISIBLE_PX, 0x2000)
        val topPos = forge.aSmallInt()
        val bottomPos = forge.anInt(topPos + MIN_VISIBLE_PX, 0x2000)
        val fakeRect = Rect(
            left = leftPos.toFloat(),
            top = topPos.toFloat(),
            right = rightPos.toFloat(),
            bottom = bottomPos.toFloat()
        )
        val mockShape = mock<RoundedCornerShape>()
        val mockPaddingModifier = mock<Modifier>()
        val mockBackgroundModifier = mock<Modifier>()
        val mockShapeModifier = mockGraphicsLayerModifier(mockShape)
        val mockPaddingModifierInfo = mock<ModifierInfo>()
        val mockBackgroundModifierInfo = mock<ModifierInfo>()
        val mockShapeModifierInfo = mock<ModifierInfo>()
        val fakeDensity = Density(fakeDensity)
        val fakeBounds = rectToBounds(fakeRect, fakeDensity.density)
        val fakeCornerSize = CornerSize(fakeCornerSizeValue.dp)
        val topPadding: Float = forge.aSmallInt().toFloat()
        val startPadding: Float = forge.aSmallInt().toFloat()
        val endPadding: Float = forge.aSmallInt().toFloat()
        val bottomPadding: Float = forge.aSmallInt().toFloat()
        whenever(mockShape.topStart) doReturn fakeCornerSize
        whenever(mockShapeModifierInfo.modifier) doReturn mockShapeModifier
        whenever(mockBackgroundModifierInfo.modifier) doReturn mockBackgroundModifier
        whenever(mockPaddingModifierInfo.modifier) doReturn mockPaddingModifier
        whenever(mockReflectionUtils.getColor(mockBackgroundModifier)) doReturn fakeColorValue
        // alpha = null → applyAlphaToColor is a no-op; color comes back unchanged
        whenever(mockReflectionUtils.getAlpha(mockBackgroundModifier)) doReturn null
        whenever(mockReflectionUtils.getTopPadding(mockPaddingModifier)) doReturn topPadding
        whenever(mockReflectionUtils.getStartPadding(mockPaddingModifier)) doReturn startPadding
        whenever(mockReflectionUtils.getBottomPadding(mockPaddingModifier)) doReturn bottomPadding
        whenever(mockReflectionUtils.getEndPadding(mockPaddingModifier)) doReturn endPadding
        whenever(mockReflectionUtils.isPaddingElement(mockPaddingModifier)) doReturn true
        whenever(mockReflectionUtils.isBackgroundElement(mockBackgroundModifier)) doReturn true
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(
            mockShapeModifierInfo,
            mockPaddingModifierInfo,
            mockBackgroundModifierInfo
        )
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)
        val size = Size(
            fakeBounds.width.toFloat() * fakeDensity.density,
            fakeBounds.height.toFloat() * fakeDensity.density
        )
        val cornerRadius = fakeCornerSize.toPx(size, fakeDensity) / fakeDensity.density

        // When
        val result = testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode)
        val expected = BackgroundInfo(
            color = fakeColorValue,
            globalBounds = GlobalBounds(
                x = fakeBounds.x,
                y = fakeBounds.y,
                width = fakeBounds.width,
                height = fakeBounds.height

            ),
            cornerRadius = cornerRadius
        )

        // Then
        assertThat(result).containsExactly(expected)
    }

    @Test
    fun `M add window offset to backgroundInfo bounds W resolveBackgroundInfo { non-zero windowOffset }`(
        forge: Forge,
        @LongForgery(min = 17L) fakeColorValue: Long,
        @Forgery fakeWindowOffset: ComposeWindowOffset
    ) {
        // Given — RUM-16362: BackgroundResolver's bounds (used for background/padding shape
        // wireframes) go through a separate code path from resolveInnerBounds, and must get the
        // same window offset applied.
        val (fakeRect, fakeBounds) = forgeBackgroundBounds(forge)
        val backgroundModifierInfo = backgroundModifierStub(color = fakeColorValue, brush = null)
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(backgroundModifierInfo)
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)

        // When
        val result = testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode, fakeWindowOffset)

        // Then
        val expected = BackgroundInfo(
            color = fakeColorValue,
            globalBounds = GlobalBounds(
                x = fakeBounds.x + fakeWindowOffset.xDp,
                y = fakeBounds.y + fakeWindowOffset.yDp,
                width = fakeBounds.width,
                height = fakeBounds.height
            )
        )
        assertThat(result).containsExactly(expected)
    }

    @Test
    fun `M read modifier info once W resolveBackgroundInfo`(
        forge: Forge,
        @LongForgery(min = 17L) fakeColorValue: Long
    ) {
        // Given
        val (fakeRect, _) = forgeBackgroundBounds(forge)
        val backgroundModifierInfo = backgroundModifierStub(color = fakeColorValue, brush = null)
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(backgroundModifierInfo)
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)

        // When
        testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode)

        // Then
        verify(mockLayoutInfo).getModifierInfo()
    }

    @Test
    fun `M return two BackgroundInfo items W resolveBackgroundInfo { stacked backgrounds }`(
        forge: Forge,
        @LongForgery(min = 17L) bottomColorValue: Long,
        @LongForgery(min = 17L) topColorValue: Long
    ) {
        // Given — two stacked backgrounds; resolveBackgroundInfo must include both in the list,
        // with each carrying the global bounds at the point the modifier was encountered.
        val (fakeRect, fakeBounds) = forgeBackgroundBounds(forge)
        val bottomBackground = backgroundModifierStub(color = bottomColorValue, brush = null)
        val topBackground = backgroundModifierStub(color = topColorValue, brush = null)
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(bottomBackground, topBackground)
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)

        // When
        val result = testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode)

        // Then — both backgrounds are present; colours match their respective modifiers.
        assertThat(result).hasSize(2)
        assertThat(result[0].color).isEqualTo(bottomColorValue)
        assertThat(result[1].color).isEqualTo(topColorValue)
        assertThat(result[0].globalBounds).isEqualTo(
            GlobalBounds(x = fakeBounds.x, y = fakeBounds.y, width = fakeBounds.width, height = fakeBounds.height)
        )
        assertThat(result[1].globalBounds).isEqualTo(
            GlobalBounds(x = fakeBounds.x, y = fakeBounds.y, width = fakeBounds.width, height = fakeBounds.height)
        )
    }

    @Test
    fun `M produce different bounds per item W resolveBackgroundInfo { padding between backgrounds }`(
        forge: Forge,
        @LongForgery(min = 17L) outerColorValue: Long,
        @LongForgery(min = 17L) innerColorValue: Long
    ) {
        // Given — [background(outer), padding, background(inner)].
        // resolveOuterBounds pre-expands by the padding, so when background(outer) is encountered
        // the bounds are the expanded outer bounds. After the padding modifier shrinks them back,
        // background(inner) gets the original inner (fakeBounds) bounds.
        val (fakeRect, fakeBounds) = forgeBackgroundBounds(forge)
        val padding = forge.anInt(min = 1, max = 20).toFloat()
        val outerBackground = backgroundModifierStub(color = outerColorValue, brush = null)
        val innerBackground = backgroundModifierStub(color = innerColorValue, brush = null)
        val mockPaddingModifier = mock<Modifier>()
        val mockPaddingModifierInfo = mock<ModifierInfo>()
        whenever(mockPaddingModifierInfo.modifier) doReturn mockPaddingModifier
        whenever(mockReflectionUtils.isPaddingElement(mockPaddingModifier)) doReturn true
        whenever(mockReflectionUtils.getTopPadding(mockPaddingModifier)) doReturn padding
        whenever(mockReflectionUtils.getStartPadding(mockPaddingModifier)) doReturn padding
        whenever(mockReflectionUtils.getBottomPadding(mockPaddingModifier)) doReturn padding
        whenever(mockReflectionUtils.getEndPadding(mockPaddingModifier)) doReturn padding
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(
            outerBackground,
            mockPaddingModifierInfo,
            innerBackground
        )
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)

        // When
        val result = testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode)

        // Then — two items, each with distinct bounds reflecting their position in the modifier chain.
        assertThat(result).hasSize(2)
        val paddingLong = padding.toLong()
        assertThat(result[0].color).isEqualTo(outerColorValue)
        assertThat(result[0].globalBounds).isEqualTo(
            GlobalBounds(
                x = fakeBounds.x - paddingLong,
                y = fakeBounds.y - paddingLong,
                width = fakeBounds.width + paddingLong * 2,
                height = fakeBounds.height + paddingLong * 2
            )
        )
        assertThat(result[1].color).isEqualTo(innerColorValue)
        assertThat(result[1].globalBounds).isEqualTo(
            GlobalBounds(x = fakeBounds.x, y = fakeBounds.y, width = fakeBounds.width, height = fakeBounds.height)
        )
    }

    @Test
    fun `M reset cornerRadius between stacked backgrounds W resolveBackgroundInfo { shape then two backgrounds }`(
        forge: Forge,
        @LongForgery(min = 17L) firstColorValue: Long,
        @LongForgery(min = 17L) secondColorValue: Long,
        @IntForgery fakeCornerSizeValue: Int
    ) {
        // Given — [shape, background1, background2].
        // The clip shape sets cornerRadius on currentBackgroundInfo; background1 consumes that and
        // resets to a fresh BackgroundInfo. background2 should therefore carry cornerRadius = 0f.
        val (fakeRect, fakeBounds) = forgeBackgroundBounds(forge)
        val density = Density(fakeDensity)
        val mockShape = mock<RoundedCornerShape>()
        val mockShapeModifier = mockGraphicsLayerModifier(mockShape)
        val mockShapeModifierInfo = mock<ModifierInfo>()
        val fakeCornerSize = CornerSize(fakeCornerSizeValue.dp)
        whenever(mockShape.topStart) doReturn fakeCornerSize
        whenever(mockShapeModifierInfo.modifier) doReturn mockShapeModifier
        val firstBackground = backgroundModifierStub(color = firstColorValue, brush = null)
        val secondBackground = backgroundModifierStub(color = secondColorValue, brush = null)
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(
            mockShapeModifierInfo,
            firstBackground,
            secondBackground
        )
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)
        val size = Size(fakeBounds.width.toFloat() * density.density, fakeBounds.height.toFloat() * density.density)
        val expectedCornerRadius = fakeCornerSize.toPx(size, density) / density.density

        // When
        val result = testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode)

        // Then — first background picks up the corner radius; second gets 0f after the reset.
        assertThat(result).hasSize(2)
        assertThat(result[0].cornerRadius).isEqualTo(expectedCornerRadius)
        assertThat(result[1].cornerRadius).isEqualTo(0f)
    }

    @Test
    fun `M fall back to brush first stop W resolveBackgroundInfo { gradient brush }`(forge: Forge) {
        // Given — Modifier.background(brush = ...) leaves BackgroundElement.color as
        // Color.Unspecified (raw value 16L); the actual fill lives on `brush`. We expect the
        // resolution to fall through to the brush and return the first stop's value.
        val (fakeRect, fakeBounds) = forgeBackgroundBounds(forge)
        val firstStop = Color.Red
        val secondStop = Color.Blue
        val mockBrush = mock<Brush>()
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = COLOR_UNSPECIFIED,
            brush = mockBrush
        )
        whenever(mockReflectionUtils.getBrushColors(mockBrush)) doReturn listOf(firstStop, secondStop)
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)

        // When
        val result = testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode)

        // Then
        assertThat(result).containsExactly(
            BackgroundInfo(
                color = firstStop.value.toLong(),
                globalBounds = GlobalBounds(
                    x = fakeBounds.x,
                    y = fakeBounds.y,
                    width = fakeBounds.width,
                    height = fakeBounds.height
                ),
                cornerRadius = 0f
            )
        )
    }

    @Test
    fun `M return solid color W resolveBackgroundInfo { SolidColor brush }`(forge: Forge) {
        // Given — Modifier.background(brush = SolidColor(c)) is unusual but valid. SolidColor is
        // accessed via its public API in ReflectionUtils (not reflection), so it is always available.
        val (fakeRect, _) = forgeBackgroundBounds(forge)
        val solidColor = Color.Green
        val solidBrush = SolidColor(solidColor)
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = COLOR_UNSPECIFIED,
            brush = solidBrush
        )
        whenever(mockReflectionUtils.getBrushColors(solidBrush)) doReturn listOf(solidColor)
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)

        // When
        val result = testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode)

        // Then
        assertThat(result.single().color).isEqualTo(solidColor.value.toLong())
    }

    @Test
    fun `M emit null color W resolveBackgroundInfo { unknown brush type }`(forge: Forge) {
        // Given — a custom Brush implementation that ReflectionUtils can't introspect. We
        // preserve the pre-fix behaviour (a wireframe is still emitted, but with a null
        // backgroundColor — invisible) rather than skipping the wireframe entirely, so the
        // shape's bounds still influence layout in the replay.
        val (fakeRect, _) = forgeBackgroundBounds(forge)
        val mockBrush = mock<Brush>()
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = COLOR_UNSPECIFIED,
            brush = mockBrush
        )
        whenever(mockReflectionUtils.getBrushColors(mockBrush)) doReturn null
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)

        // When
        val result = testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode)

        // Then
        assertThat(result).hasSize(1)
        assertThat(result.single().color).isNull()
    }

    @Test
    fun `M emit null color W resolveBackgroundInfo { brush returns empty color list }`(forge: Forge) {
        // Given — getBrushColors returns an empty list (reflection succeeded but the colors field
        // was unexpectedly empty). This is treated the same as an unknown brush type: a wireframe
        // is emitted with null color to preserve layout space.
        val (fakeRect, _) = forgeBackgroundBounds(forge)
        val mockBrush = mock<Brush>()
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = COLOR_UNSPECIFIED,
            brush = mockBrush
        )
        whenever(mockReflectionUtils.getBrushColors(mockBrush)) doReturn emptyList()
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)

        // When
        val result = testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode)

        // Then
        assertThat(result).hasSize(1)
        assertThat(result.single().color).isNull()
    }

    @Test
    fun `M return null W resolveBackgroundColor { brush returns empty color list }`() {
        // Given — mirrors the resolveBackgroundInfo empty-list case but through resolveBackgroundColor.
        val mockBrush = mock<Brush>()
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = COLOR_UNSPECIFIED,
            brush = mockBrush
        )
        whenever(mockReflectionUtils.getBrushColors(mockBrush)) doReturn emptyList()
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)

        // When
        val result = testedSemanticsUtils.resolveBackgroundColor(mockSemanticsNode)

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M prefer color over brush W resolveBackgroundInfo { both color and brush set }`(
        forge: Forge,
        @LongForgery(min = 17L) explicitColorValue: Long
    ) {
        // Given — when BackgroundElement.color is explicitly set (not Unspecified) we must use
        // it, even if some future Compose version starts setting brush in parallel.
        val (fakeRect, _) = forgeBackgroundBounds(forge)
        val mockBrush = mock<Brush>()
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = explicitColorValue,
            brush = mockBrush
        )
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)

        // When
        val result = testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode)

        // Then
        assertThat(result.single().color).isEqualTo(explicitColorValue)
        // Brush must not be consulted when the color is already set.
        verify(mockReflectionUtils, never()).getBrushColors(any())
    }

    @Test
    fun `M fall back to brush W resolveBackgroundInfo { null color and brush set }`(forge: Forge) {
        // Given — getColor returns null (field inaccessible via reflection). Both null and
        // Color.Unspecified trigger the brush fallback; this test exercises the null path.
        val (fakeRect, _) = forgeBackgroundBounds(forge)
        val firstStop = Color.Cyan
        val mockBrush = mock<Brush>()
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = null,
            brush = mockBrush
        )
        whenever(mockReflectionUtils.getBrushColors(mockBrush)) doReturn listOf(firstStop)
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)

        // When
        val result = testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode)

        // Then
        assertThat(result.single().color).isEqualTo(firstStop.value.toLong())
    }

    @Test
    fun `M emit null color W resolveBackgroundInfo { null color and no brush }`(forge: Forge) {
        // Given
        val (fakeRect, _) = forgeBackgroundBounds(forge)
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = null,
            brush = null
        )
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)

        // When
        val result = testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode)

        // Then
        assertThat(result).hasSize(1)
        assertThat(result.single().color).isNull()
    }

    // region alpha tests

    @Test
    fun `M apply modifier alpha to solid color W resolveBackgroundColor { alpha less than 1 }`(
        // Float.MIN_VALUE as lower bound avoids alpha=0f (fully-transparent degenerate case,
        // which is covered by its own dedicated test below).
        @FloatForgery(min = Float.MIN_VALUE, max = 1f) fakeAlpha: Float
    ) {
        // Given — Modifier.background(brush = SolidColor(Color.Red), alpha = fakeAlpha) stores the
        // color in the brush field (not the color field) and the alpha in BackgroundElement.alpha.
        // We simulate this here by supplying an opaque red via the color path with a non-unity alpha,
        // which exercises applyAlphaToColor independently of which branch produced the color.
        val opaqueRed = Color.Red
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = opaqueRed.value.toLong(),
            brush = null,
            alpha = fakeAlpha
        )
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)

        // When
        val result = testedSemanticsUtils.resolveBackgroundColor(mockSemanticsNode)

        // Then — the returned color must carry the blended alpha channel.
        // Compose stores color components as 16-bit half-floats, so we compute expectedAlpha
        // via the same Color.copy() round-trip the implementation uses, rather than using
        // 32-bit float arithmetic which would disagree after half-float rounding.
        val resultColor = result?.let { Color(it.toULong()) }
        val expectedAlpha = opaqueRed.copy(alpha = (opaqueRed.alpha * fakeAlpha).coerceIn(0f, 1f)).alpha
        assertThat(resultColor?.alpha).isCloseTo(expectedAlpha, org.assertj.core.data.Offset.offset(0.01f))
        // RGB channels must be preserved (half-float precision, tolerance 0.01f)
        assertThat(resultColor?.red).isCloseTo(opaqueRed.red, org.assertj.core.data.Offset.offset(0.01f))
        assertThat(resultColor?.green).isCloseTo(opaqueRed.green, org.assertj.core.data.Offset.offset(0.01f))
        assertThat(resultColor?.blue).isCloseTo(opaqueRed.blue, org.assertj.core.data.Offset.offset(0.01f))
    }

    @Test
    fun `M not change color W resolveBackgroundColor { alpha is 1f }`(
        @LongForgery(min = 17L) fakeColorValue: Long
    ) {
        // Given
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = fakeColorValue,
            brush = null,
            alpha = 1f
        )
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)

        // When
        val result = testedSemanticsUtils.resolveBackgroundColor(mockSemanticsNode)

        // Then — alpha == 1f is a no-op; raw value must come back unchanged
        assertThat(result).isEqualTo(fakeColorValue)
    }

    @Test
    fun `M not change color W resolveBackgroundColor { alpha is null }`(
        @LongForgery(min = 17L) fakeColorValue: Long
    ) {
        // Given — alpha field inaccessible via reflection → null
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = fakeColorValue,
            brush = null,
            alpha = null
        )
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)

        // When
        val result = testedSemanticsUtils.resolveBackgroundColor(mockSemanticsNode)

        // Then — null alpha is treated as 1f (no-op)
        assertThat(result).isEqualTo(fakeColorValue)
    }

    @Test
    fun `M apply modifier alpha to brush first stop W resolveBackgroundColor { brush with alpha less than 1 }`(
        // Float.MIN_VALUE as lower bound excludes the degenerate alpha=0f case (own test below).
        @FloatForgery(min = Float.MIN_VALUE, max = 1f) fakeAlpha: Float
    ) {
        // Given — opaque green as first brush stop
        val firstStop = Color.Green
        val mockBrush = mock<Brush>()
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = COLOR_UNSPECIFIED,
            brush = mockBrush,
            alpha = fakeAlpha
        )
        whenever(mockReflectionUtils.getBrushColors(mockBrush)) doReturn listOf(firstStop)
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)

        // When
        val result = testedSemanticsUtils.resolveBackgroundColor(mockSemanticsNode)

        // Then — use the Color.copy() round-trip to derive the expected alpha,
        // matching the half-float encoding used by Compose internally.
        val resultColor = result?.let { Color(it.toULong()) }
        val expectedAlpha = firstStop.copy(alpha = (firstStop.alpha * fakeAlpha).coerceIn(0f, 1f)).alpha
        assertThat(resultColor?.alpha).isCloseTo(expectedAlpha, org.assertj.core.data.Offset.offset(0.01f))
        assertThat(resultColor?.green).isCloseTo(firstStop.green, org.assertj.core.data.Offset.offset(0.01f))
    }

    @Test
    fun `M apply modifier alpha to solid color W resolveBackgroundInfo { alpha less than 1 }`(
        forge: Forge,
        @FloatForgery(min = Float.MIN_VALUE, max = 1f) fakeAlpha: Float
    ) {
        // Given — opaque blue solid color with a modifier-level alpha
        val (fakeRect, fakeBounds) = forgeBackgroundBounds(forge)
        val opaqueBlue = Color.Blue
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = opaqueBlue.value.toLong(),
            brush = null,
            alpha = fakeAlpha
        )
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)

        // When
        val result = testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode)

        // Then — BackgroundInfo.color must carry the blended alpha; bounds must be preserved.
        // Use Color.copy() to derive expectedAlpha through the same half-float round-trip.
        assertThat(result).hasSize(1)
        val resultColor = result.single().color?.let { Color(it.toULong()) }
        val expectedAlpha = opaqueBlue.copy(alpha = (opaqueBlue.alpha * fakeAlpha).coerceIn(0f, 1f)).alpha
        assertThat(resultColor?.alpha).isCloseTo(expectedAlpha, org.assertj.core.data.Offset.offset(0.01f))
        assertThat(resultColor?.blue).isCloseTo(opaqueBlue.blue, org.assertj.core.data.Offset.offset(0.01f))
        assertThat(result.single().globalBounds).isEqualTo(
            GlobalBounds(x = fakeBounds.x, y = fakeBounds.y, width = fakeBounds.width, height = fakeBounds.height)
        )
    }

    @Test
    fun `M apply modifier alpha to brush first stop W resolveBackgroundInfo { brush with alpha less than 1 }`(
        forge: Forge,
        @FloatForgery(min = Float.MIN_VALUE, max = 1f) fakeAlpha: Float
    ) {
        // Given — opaque red as first stop of a gradient brush, plus a modifier-level alpha
        val (fakeRect, _) = forgeBackgroundBounds(forge)
        val firstStop = Color.Red
        val mockBrush = mock<Brush>()
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = COLOR_UNSPECIFIED,
            brush = mockBrush,
            alpha = fakeAlpha
        )
        whenever(mockReflectionUtils.getBrushColors(mockBrush)) doReturn listOf(firstStop, Color.Blue)
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)

        // When
        val result = testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode)

        // Then — use Color.copy() round-trip to derive expectedAlpha after half-float encoding.
        assertThat(result).hasSize(1)
        val resultColor = result.single().color?.let { Color(it.toULong()) }
        val expectedAlpha = firstStop.copy(alpha = (firstStop.alpha * fakeAlpha).coerceIn(0f, 1f)).alpha
        assertThat(resultColor?.alpha).isCloseTo(expectedAlpha, org.assertj.core.data.Offset.offset(0.01f))
        assertThat(resultColor?.red).isCloseTo(firstStop.red, org.assertj.core.data.Offset.offset(0.01f))
    }

    @Test
    fun `M return COLOR_UNSPECIFIED W resolveBackgroundColor { alpha is 0f }`(
        @LongForgery(min = 17L) fakeColorValue: Long
    ) {
        // Given — a solid-color background with alpha = 0f (fully invisible). This exercises
        // the color path of resolveBackgroundElementColor (brush = null, color != Unspecified).
        // applyAlphaToColor normalises alpha=0f to COLOR_UNSPECIFIED so that AbstractSemanticsNodeMapper
        // .convertColor() returns null (no fill), consistent with the existing "no color" contract.
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = fakeColorValue,
            brush = null,
            alpha = 0f
        )
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)

        // When
        val result = testedSemanticsUtils.resolveBackgroundColor(mockSemanticsNode)

        // Then — COLOR_UNSPECIFIED signals "no fill" to downstream convertColor.
        assertThat(result).isEqualTo(COLOR_UNSPECIFIED)
    }

    @Test
    fun `M emit null color W resolveBackgroundInfo { alpha is 0f }`(forge: Forge) {
        // Given — alpha=0f makes the element fully invisible. applyAlphaToColor returns
        // COLOR_UNSPECIFIED, so BackgroundInfo.color should be COLOR_UNSPECIFIED (convertColor
        // will produce null backgroundColor in the wireframe).
        val (fakeRect, _) = forgeBackgroundBounds(forge)
        val opaqueRed = Color.Red
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = opaqueRed.value.toLong(),
            brush = null,
            alpha = 0f
        )
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)

        // When
        val result = testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode)

        // Then — wireframe is emitted (size=1) but color is COLOR_UNSPECIFIED ("no fill").
        assertThat(result).hasSize(1)
        assertThat(result.single().color).isEqualTo(COLOR_UNSPECIFIED)
    }

    @Test
    fun `M return COLOR_UNSPECIFIED W resolveBackgroundColor { brush with alpha is 0f }`() {
        // Given — the realistic Modifier.background(brush = ..., alpha = 0f) scenario.
        // The color field is Unspecified (brush overload), so we go through the brush path.
        // applyAlphaToColor still normalises alpha=0f to COLOR_UNSPECIFIED.
        val firstStop = Color.Red
        val mockBrush = mock<Brush>()
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = COLOR_UNSPECIFIED,
            brush = mockBrush,
            alpha = 0f
        )
        whenever(mockReflectionUtils.getBrushColors(mockBrush)) doReturn listOf(firstStop)
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)

        // When
        val result = testedSemanticsUtils.resolveBackgroundColor(mockSemanticsNode)

        // Then — fully invisible brush background yields COLOR_UNSPECIFIED (→ null fill in wireframe).
        assertThat(result).isEqualTo(COLOR_UNSPECIFIED)
    }

    @Test
    fun `M emit COLOR_UNSPECIFIED color W resolveBackgroundInfo { brush with alpha is 0f }`(forge: Forge) {
        // Given — Modifier.background(brush = linearGradient(...), alpha = 0f).
        // Even though the brush has a valid first stop, the modifier-level alpha=0f
        // makes the element invisible → BackgroundInfo.color should be COLOR_UNSPECIFIED.
        val (fakeRect, _) = forgeBackgroundBounds(forge)
        val firstStop = Color.Red
        val mockBrush = mock<Brush>()
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = COLOR_UNSPECIFIED,
            brush = mockBrush,
            alpha = 0f
        )
        whenever(mockReflectionUtils.getBrushColors(mockBrush)) doReturn listOf(firstStop)
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)

        // When
        val result = testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode)

        // Then — wireframe is still emitted (size=1) but color is COLOR_UNSPECIFIED ("no fill").
        assertThat(result).hasSize(1)
        assertThat(result.single().color).isEqualTo(COLOR_UNSPECIFIED)
    }

    @Test
    fun `M apply compounded alpha W resolveBackgroundColor { source color and modifier both semi-transparent }`(
        @FloatForgery(min = Float.MIN_VALUE, max = 1f) sourceAlpha: Float,
        @FloatForgery(min = Float.MIN_VALUE, max = 1f) modifierAlpha: Float
    ) {
        // Given — a source color that is itself semi-transparent (alpha < 1f), combined with a
        // modifier-level alpha. The result should multiply both alphas. For example, a 50%-alpha
        // source combined with a 50%-alpha modifier yields ~25% visible.
        val semiColor = Color.Red.copy(alpha = sourceAlpha)
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = semiColor.value.toLong(),
            brush = null,
            alpha = modifierAlpha
        )
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(mockBackgroundModifierInfo)

        // When
        val result = testedSemanticsUtils.resolveBackgroundColor(mockSemanticsNode)

        // Then — Use the Color.copy() round-trip for expectedAlpha to match half-float precision.
        val resultColor = result?.let { Color(it.toULong()) }
        val blended = (semiColor.alpha * modifierAlpha).coerceIn(0f, 1f)
        val expectedAlpha = semiColor.copy(alpha = blended).alpha
        assertThat(resultColor?.alpha).isCloseTo(expectedAlpha, org.assertj.core.data.Offset.offset(0.01f))
        // RGB channels must survive the multiplication unchanged.
        assertThat(resultColor?.red).isCloseTo(semiColor.red, org.assertj.core.data.Offset.offset(0.01f))
    }

    @Test
    fun `M return backgroundInfo W resolveBackgroundInfo { brush with padding and shape }`(
        forge: Forge,
        @IntForgery fakeCornerSizeValue: Int
    ) {
        // Given — exercises the full modifier chain (clip-shape → padding → brush background)
        // through resolveBackgroundInfo, mirroring the colour-path test but for the brush path.
        val (fakeRect, fakeBounds) = forgeBackgroundBounds(forge)
        val density = Density(fakeDensity)
        val mockShape = mock<RoundedCornerShape>()
        val mockPaddingModifier = mock<Modifier>()
        val mockShapeModifier = mockGraphicsLayerModifier(mockShape)
        val mockPaddingModifierInfo = mock<ModifierInfo>()
        val mockShapeModifierInfo = mock<ModifierInfo>()
        val fakeCornerSize = CornerSize(fakeCornerSizeValue.dp)
        val topPadding: Float = forge.aSmallInt().toFloat()
        val startPadding: Float = forge.aSmallInt().toFloat()
        val endPadding: Float = forge.aSmallInt().toFloat()
        val bottomPadding: Float = forge.aSmallInt().toFloat()
        val firstStop = Color.Magenta
        val mockBrush = mock<Brush>()
        val mockBackgroundModifierInfo = backgroundModifierStub(
            color = COLOR_UNSPECIFIED,
            brush = mockBrush
        )
        whenever(mockShape.topStart) doReturn fakeCornerSize
        whenever(mockShapeModifierInfo.modifier) doReturn mockShapeModifier
        whenever(mockPaddingModifierInfo.modifier) doReturn mockPaddingModifier
        whenever(mockReflectionUtils.getBrushColors(mockBrush)) doReturn listOf(firstStop)
        whenever(mockReflectionUtils.getTopPadding(mockPaddingModifier)) doReturn topPadding
        whenever(mockReflectionUtils.getStartPadding(mockPaddingModifier)) doReturn startPadding
        whenever(mockReflectionUtils.getBottomPadding(mockPaddingModifier)) doReturn bottomPadding
        whenever(mockReflectionUtils.getEndPadding(mockPaddingModifier)) doReturn endPadding
        whenever(mockReflectionUtils.isPaddingElement(mockPaddingModifier)) doReturn true
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(
            mockShapeModifierInfo,
            mockPaddingModifierInfo,
            mockBackgroundModifierInfo
        )
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeRect
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset(fakeRect.left, fakeRect.top)
        val size = Size(
            fakeBounds.width.toFloat() * density.density,
            fakeBounds.height.toFloat() * density.density
        )
        val expectedCornerRadius = fakeCornerSize.toPx(size, density) / density.density

        // When
        val result = testedSemanticsUtils.resolveBackgroundInfo(mockSemanticsNode)

        // Then — first brush stop is used as color; padding shrinks bounds; corner radius is set.
        assertThat(result).hasSize(1)
        val info = result.single()
        assertThat(info.color).isEqualTo(firstStop.value.toLong())
        assertThat(info.cornerRadius).isEqualTo(expectedCornerRadius)
        assertThat(info.globalBounds).isEqualTo(
            GlobalBounds(
                x = fakeBounds.x,
                y = fakeBounds.y,
                width = fakeBounds.width,
                height = fakeBounds.height
            )
        )
    }

    // endregion

    private fun forgeBackgroundBounds(forge: Forge): Pair<Rect, GlobalBounds> {
        val leftPos = forge.aSmallInt()
        val rightPos = forge.anInt(leftPos + MIN_VISIBLE_PX, 0x2000)
        val topPos = forge.aSmallInt()
        val bottomPos = forge.anInt(topPos + MIN_VISIBLE_PX, 0x2000)
        val rect = Rect(
            left = leftPos.toFloat(),
            top = topPos.toFloat(),
            right = rightPos.toFloat(),
            bottom = bottomPos.toFloat()
        )
        return rect to rectToBounds(rect, fakeDensity)
    }

    private fun backgroundModifierStub(
        color: Long?,
        brush: Brush?,
        alpha: Float? = null
    ): ModifierInfo {
        val modifier = mock<Modifier>()
        val info = mock<ModifierInfo>()
        whenever(info.modifier) doReturn modifier
        whenever(mockReflectionUtils.isBackgroundElement(modifier)) doReturn true
        whenever(mockReflectionUtils.getColor(modifier)) doReturn color
        whenever(mockReflectionUtils.getBrush(modifier)) doReturn brush
        whenever(mockReflectionUtils.getAlpha(modifier)) doReturn alpha
        return info
    }

    /**
     * A `graphicsLayer` modifier exposing [shape] through [InspectableValue.inspectableElements] -
     * the public mechanism [BackgroundResolver] reads `shape` through, not reflection.
     */
    private fun mockGraphicsLayerModifier(shape: Shape): Modifier {
        val modifier = mock<Modifier>(extraInterfaces = arrayOf(InspectableValue::class))
        val inspectable = modifier as InspectableValue
        whenever(inspectable.nameFallback) doReturn "graphicsLayer"
        whenever(inspectable.inspectableElements) doReturn sequenceOf(ValueElement("shape", shape))
        return modifier
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `M copy untinted image once W resolveCompositionPainter { copy succeeds or fails }`(copySucceeds: Boolean) {
        // Given
        val painter: BitmapPainter = mock()
        val source: Bitmap = mock()
        val frozen: Bitmap = mock()
        whenever(mockReflectionUtils.getLocalImagePainter(fakeImageModifiers)) doReturn painter
        whenever(mockReflectionUtils.getBitmapInBitmapPainter(painter)) doReturn source
        whenever(mockReflectionUtils.getImageAlpha(fakeImageModifiers)) doReturn 1f
        whenever(mockReflectionUtils.getContentScale(fakeImageModifiers)) doReturn ContentScale.Fit
        whenever(mockReflectionUtils.getAlignment(fakeImageModifiers)) doReturn Alignment.Center
        whenever(source.width) doReturn 120
        whenever(source.height) doReturn 80
        whenever(source.config) doReturn Bitmap.Config.ARGB_8888
        whenever(source.copy(Bitmap.Config.ARGB_8888, false)) doReturn frozen.takeIf { copySucceeds }

        // When
        val result = resolveImage()

        // Then - success returns the owned frozen copy without allocating a second render bitmap.
        // Android bitmap allocation is unavailable in this JVM test, so an extra draw would fail.
        assertThat(result?.bitmap).isSameAs(frozen.takeIf { copySucceeds })
        verify(source).copy(Bitmap.Config.ARGB_8888, false)
        verify(source, never()).recycle()
        verify(frozen, never()).recycle()
    }

    @Test
    fun `M reject a masked contextual image before reading pixels W resolveCompositionPainter`() {
        // Given
        val painter: BitmapPainter = mock()
        whenever(mockReflectionUtils.getAsyncImagePainter(fakeImageModifiers)) doReturn painter

        // When
        val result = testedSemanticsUtils.resolveCompositionPainter(
            mockSemanticsNode,
            fakeImageModifiers,
            null,
            mockInternalLogger,
            null,
            canCapture = { contextual -> !contextual }
        ) { true }

        // Then
        assertThat(result).isNull()
        verify(mockReflectionUtils, never()).getBitmapInBitmapPainter(any())
    }

    @ParameterizedTest
    @CsvSource("1000, 500, 100, 50, 150, 75", "4000, 2000, 0, 0, 2828, 1414")
    fun `M scale large sources instead of a placeholder W resolveCompositionPainter`(
        sourceWidth: Int,
        sourceHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
        expectedWidth: Int,
        expectedHeight: Int
    ) {
        // Given: a 1000px photo in a 100px slot, or an 8 MP photo with no known display size.
        val painter: BitmapPainter = mock()
        val source: Bitmap = mock()
        val pixels: Bitmap = mock()
        val resources: CompositionSourceImageResources = mock()
        whenever(mockReflectionUtils.getLocalImagePainter(fakeImageModifiers)) doReturn painter
        whenever(mockReflectionUtils.getBitmapInBitmapPainter(painter)) doReturn source
        whenever(mockReflectionUtils.getImageAlpha(fakeImageModifiers)) doReturn 1f
        whenever(source.width) doReturn sourceWidth
        whenever(source.height) doReturn sourceHeight
        whenever(source.config) doReturn Bitmap.Config.ARGB_8888
        val displaySize = IntSize(displayWidth, displayHeight).takeIf { displayWidth > 0 }

        // When
        val result = mockStatic(Bitmap::class.java).use { factory ->
            factory.`when`<Bitmap> {
                Bitmap.createBitmap(expectedWidth, expectedHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(pixels)
            mockConstruction(Canvas::class.java).use {
                testedSemanticsUtils.resolveCompositionPainter(
                    mockSemanticsNode,
                    fakeImageModifiers,
                    displaySize,
                    mockInternalLogger,
                    resources,
                    { true }
                ) { true }
            }
        }

        // Then: the scaled copy belongs to this display size and is never shared as a resource.
        assertThat(checkNotNull(result).bitmap).isSameAs(pixels)
        assertThat(result.isShared).isFalse()
        verify(source, never()).copy(any(), any())
        verifyNoInteractions(resources)
    }

    @Test
    fun `M reuse resolved image resources while refreshing placement W resolveCompositionPainter`() {
        // Given
        val painter: BitmapPainter = mock()
        val source: Bitmap = mock()
        val resources: CompositionSourceImageResources = mock()
        whenever(mockReflectionUtils.getLocalImagePainter(fakeImageModifiers)) doReturn painter
        whenever(mockReflectionUtils.getBitmapInBitmapPainter(painter)) doReturn source
        whenever(mockReflectionUtils.getImageAlpha(fakeImageModifiers)) doReturn 1f
        whenever(source.width) doReturn 120
        whenever(source.height) doReturn 80
        whenever(source.config) doReturn Bitmap.Config.HARDWARE
        whenever(resources.findResourceId(source)) doReturn "existing-image"
        whenever(mockReflectionUtils.getContentScale(fakeImageModifiers)) doReturn ContentScale.Crop
        whenever(mockReflectionUtils.getAlignment(fakeImageModifiers)) doReturn Alignment.BottomEnd

        // When
        val image = testedSemanticsUtils.resolveCompositionPainter(
            mockSemanticsNode,
            fakeImageModifiers,
            null,
            mockInternalLogger,
            resources,
            { true }
        ) { true }!!

        // Then
        assertThat(image.bitmap).isSameAs(source)
        assertThat(image.sourceResourceId).isEqualTo("existing-image")
        assertThat(image.contentScale).isEqualTo(ContentScale.Crop)
        assertThat(image.alignment).isEqualTo(Alignment.BottomEnd)
        assertThat(image.isShared).isTrue()
        verify(source, never()).copy(any(), any())
        verify(resources, never()).registerSourceCopy(any(), any())
        image.recycleIfOwned()
        verify(source, never()).recycle()
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M retain source copy fallback when reuse is unavailable W resolveCompositionPainter`(allowed: Boolean) {
        // Given
        val painter: BitmapPainter = mock()
        val source: Bitmap = mock()
        val frozen: Bitmap = mock()
        val resources: CompositionSourceImageResources = mock()
        whenever(mockReflectionUtils.getLocalImagePainter(fakeImageModifiers)) doReturn painter
        whenever(mockReflectionUtils.getBitmapInBitmapPainter(painter)) doReturn source
        whenever(mockReflectionUtils.getImageAlpha(fakeImageModifiers)) doReturn 1f
        whenever(source.width) doReturn 120
        whenever(source.height) doReturn 80
        whenever(source.config) doReturn Bitmap.Config.HARDWARE
        whenever(source.copy(Bitmap.Config.ARGB_8888, false)) doReturn frozen

        // When
        val image = testedSemanticsUtils.resolveCompositionPainter(
            mockSemanticsNode,
            fakeImageModifiers,
            null,
            mockInternalLogger,
            resources,
            { true }
        ) { allowed }!!

        // Then
        assertThat(image.bitmap).isSameAs(frozen)
        assertThat(image.sourceResourceId).isNull()
        verify(source).copy(Bitmap.Config.ARGB_8888, false)
        if (allowed) {
            verify(resources).findResourceId(source)
            verify(resources).registerSourceCopy(source, frozen)
        } else {
            verify(resources, never()).findResourceId(any())
            verify(resources, never()).registerSourceCopy(any(), any())
        }
    }

    @Test
    fun `M evaluate contextual image policy before resource lookup W resolveCompositionPainter`() {
        // Given
        val painter: BitmapPainter = mock()
        val source: Bitmap = mock()
        val frozen: Bitmap = mock()
        val resources: CompositionSourceImageResources = mock()
        whenever(mockReflectionUtils.getAsyncImagePainter(fakeImageModifiers)) doReturn painter
        whenever(mockReflectionUtils.getBitmapInBitmapPainter(painter)) doReturn source
        whenever(mockReflectionUtils.getImageAlpha(fakeImageModifiers)) doReturn 1f
        whenever(source.width) doReturn 120
        whenever(source.height) doReturn 80
        whenever(source.config) doReturn Bitmap.Config.HARDWARE
        whenever(source.copy(Bitmap.Config.ARGB_8888, false)) doReturn frozen
        var contextual: Boolean? = null

        // When
        val image = testedSemanticsUtils.resolveCompositionPainter(
            mockSemanticsNode,
            fakeImageModifiers,
            null,
            mockInternalLogger,
            resources,
            { true }
        ) {
            contextual = it
            !it
        }!!

        // Then
        assertThat(contextual).isTrue()
        assertThat(image.sourceResourceId).isNull()
        verify(resources, never()).findResourceId(any())
        verify(resources, never()).registerSourceCopy(any(), any())
    }

    @Test
    fun `M reuse source pixels while refreshing layout metadata W resolveCompositionPainter`() {
        // Given
        val painter: BitmapPainter = mock()
        val source: Bitmap = mock()
        val frozen: Bitmap = mock()
        whenever(mockReflectionUtils.getLocalImagePainter(fakeImageModifiers)) doReturn painter
        whenever(mockReflectionUtils.getBitmapInBitmapPainter(painter)) doReturn source
        whenever(mockReflectionUtils.getImageAlpha(fakeImageModifiers)) doReturn 1f
        whenever(mockReflectionUtils.getContentScale(fakeImageModifiers)) doReturn ContentScale.Fit
        whenever(source.width) doReturn 120
        whenever(source.height) doReturn 80
        whenever(source.config) doReturn Bitmap.Config.ARGB_8888
        whenever(source.copy(Bitmap.Config.ARGB_8888, false)) doReturn frozen

        // When
        val first = checkNotNull(resolveImage())
        whenever(mockReflectionUtils.getContentScale(fakeImageModifiers)) doReturn ContentScale.Crop
        whenever(mockReflectionUtils.getAlignment(fakeImageModifiers)) doReturn Alignment.BottomEnd
        val updated = checkNotNull(resolveImage())

        // Then - placement remains current while the frozen pixels are shared read-only.
        assertThat(first.bitmap).isSameAs(frozen)
        assertThat(updated.bitmap).isSameAs(frozen)
        assertThat(updated.contentScale).isSameAs(ContentScale.Crop)
        assertThat(updated.alignment).isSameAs(Alignment.BottomEnd)
        assertThat(first.isShared && updated.isShared).isTrue()
        verify(source).copy(Bitmap.Config.ARGB_8888, false)
        verify(source, never()).recycle()
        verify(frozen, never()).recycle()
    }

    @Test
    fun `M return the bitmap without copying W resolveSemanticsPainter { local image }`(forge: Forge) {
        // Given
        val mockVectorPainter = mock<VectorPainter>()
        val mockBitmap = mock<Bitmap>()
        val fakeContentScale = ContentScale.Crop
        val fakeAlignment = Alignment.TopStart
        whenever(mockReflectionUtils.getLocalImagePainter(mockModifier)) doReturn mockVectorPainter
        whenever(mockReflectionUtils.getBitmapInVectorPainter(mockVectorPainter)) doReturn mockBitmap
        whenever(mockReflectionUtils.getContentScale(mockModifier)) doReturn fakeContentScale
        whenever(mockReflectionUtils.getAlignment(mockModifier)) doReturn fakeAlignment
        whenever(mockBitmap.config) doReturn forge.anElementFrom(
            Bitmap.Config.ARGB_8888,
            Bitmap.Config.RGB_565,
            Bitmap.Config.ALPHA_8,
            Bitmap.Config.HARDWARE
        )

        // When
        val result = testedSemanticsUtils.resolveSemanticsPainter(
            mockSemanticsNode,
            ImagePrivacy.MASK_NONE,
            mockInternalLogger
        )

        // Then
        assertThat(result).isEqualTo(
            BitmapInfo(
                bitmap = mockBitmap,
                isContextualImage = false,
                contentScale = fakeContentScale,
                alignment = fakeAlignment
            )
        )
        verify(mockBitmap, never()).copy(any(), any())
    }

    @Test
    fun `M look up painter modifier once W resolveSemanticsPainter { local image }`() {
        // Given
        val mockVectorPainter = mock<VectorPainter>()
        whenever(mockReflectionUtils.getLocalImagePainter(mockModifier)) doReturn mockVectorPainter
        whenever(mockReflectionUtils.getBitmapInVectorPainter(mockVectorPainter)) doReturn mock()

        // When
        testedSemanticsUtils.resolveSemanticsPainter(mockSemanticsNode, ImagePrivacy.MASK_NONE, mockInternalLogger)

        // Then
        verify(mockReflectionUtils).getPainterModifierInfo(mockSemanticsNode)
        verify(mockLayoutInfo, never()).getModifierInfo()
    }

    @Test
    fun `M return null content scale and alignment W resolveSemanticsPainter { no painter modifier }`() {
        // Given
        val mockBitmapPainter = mock<BitmapPainter>()
        whenever(mockReflectionUtils.getPainterModifierInfo(mockSemanticsNode)) doReturn null
        whenever(mockReflectionUtils.getAsyncImagePainter(mockSemanticsNode)) doReturn mockBitmapPainter
        whenever(mockReflectionUtils.getBitmapInBitmapPainter(mockBitmapPainter)) doReturn mock()

        // When
        val result = testedSemanticsUtils.resolveSemanticsPainter(
            mockSemanticsNode,
            ImagePrivacy.MASK_NONE,
            mockInternalLogger
        )

        // Then
        val bitmapInfo = checkNotNull(result) { "Expected the async painter bitmap" }
        assertThat(bitmapInfo.contentScale).isNull()
        assertThat(bitmapInfo.alignment).isNull()
        verify(mockReflectionUtils, never()).getLocalImagePainter(any<Modifier>())
    }

    @Test
    fun `M return async bitmap W resolveSemanticsPainter { async image }`(
        @IntForgery(min = 1000, max = 5000) fakeSizePx: Int
    ) {
        // Given
        val mockBitmapPainter = mock<BitmapPainter>()
        val mockBitmap = mock<Bitmap> {
            on { width } doReturn fakeSizePx
            on { height } doReturn fakeSizePx
        }
        val fakeContentScale = ContentScale.FillWidth
        val fakeAlignment = Alignment.BottomEnd
        whenever(mockReflectionUtils.getAsyncImagePainter(mockSemanticsNode)) doReturn mockBitmapPainter
        whenever(mockReflectionUtils.getBitmapInBitmapPainter(mockBitmapPainter)) doReturn mockBitmap
        whenever(mockReflectionUtils.isAsyncImagePainter(mockBitmapPainter)) doReturn false
        whenever(mockReflectionUtils.getContentScale(mockModifier)) doReturn fakeContentScale
        whenever(mockReflectionUtils.getAlignment(mockModifier)) doReturn fakeAlignment

        // When
        val result = testedSemanticsUtils.resolveSemanticsPainter(
            mockSemanticsNode,
            ImagePrivacy.MASK_NONE,
            mockInternalLogger
        )

        // Then
        assertThat(result).isEqualTo(
            BitmapInfo(
                bitmap = mockBitmap,
                isContextualImage = true,
                contentScale = fakeContentScale,
                alignment = fakeAlignment
            )
        )
        verify(mockBitmap, never()).copy(any(), any())
    }

    @RepeatedTest(REPEAT_COUNT)
    fun `M mark contextual W resolveSemanticsPainter { image of 100dp or more }`(
        forge: Forge,
        @BoolForgery fakeIsWidthLarge: Boolean
    ) {
        // Given
        val fakeThresholdPx = ceil(IMAGE_DIMEN_CONSIDERED_PII_IN_DP * fakeDensity).toInt()
        val fakeSmallPx = forge.anInt(min = 1, max = fakeThresholdPx)
        val fakeLargePx = fakeThresholdPx + forge.anInt(min = 0, max = 1000)
        val fakeBitmap = stubImagePainter(
            forge.aValueFrom(PainterKind::class.java),
            if (fakeIsWidthLarge) fakeLargePx else fakeSmallPx,
            if (fakeIsWidthLarge) fakeSmallPx else fakeLargePx
        )

        // When
        val result = testedSemanticsUtils.resolveSemanticsPainter(
            mockSemanticsNode,
            ImagePrivacy.MASK_NONE,
            mockInternalLogger
        )

        // Then
        assertThat(result).isEqualTo(BitmapInfo(bitmap = fakeBitmap, isContextualImage = true))
    }

    @RepeatedTest(REPEAT_COUNT)
    fun `M not mark contextual W resolveSemanticsPainter { image under 100dp }`(
        forge: Forge
    ) {
        // Given
        val fakeMaxPx = ceil(IMAGE_DIMEN_CONSIDERED_PII_IN_DP * fakeDensity).toInt()
        val fakeBitmap = stubImagePainter(
            forge.aValueFrom(PainterKind::class.java),
            forge.anInt(min = 1, max = fakeMaxPx),
            forge.anInt(min = 1, max = fakeMaxPx)
        )

        // When
        val result = testedSemanticsUtils.resolveSemanticsPainter(
            mockSemanticsNode,
            ImagePrivacy.MASK_NONE,
            mockInternalLogger
        )

        // Then
        assertThat(result).isEqualTo(BitmapInfo(bitmap = fakeBitmap, isContextualImage = false))
    }

    @Test
    fun `M return painter snapshot W resolveSemanticsPainter { ALPHA_8 bitmap }`(forge: Forge) {
        // Given
        val mockSnapshot = mock<Bitmap>()
        val (stubPainter, stubMask) = stubAlpha8Painter(forge)
        whenever(
            mockPainterSnapshotResolver.resolveSnapshot(
                stubMask,
                stubPainter,
                mockSemanticsNode,
                mockModifierInfo,
                fakeAlpha8ContentScale,
                mockInternalLogger
            )
        ) doReturn mockSnapshot

        // When
        val result = testedSemanticsUtils.resolveSemanticsPainter(
            mockSemanticsNode,
            ImagePrivacy.MASK_NONE,
            mockInternalLogger
        )

        // Then
        assertThat(result).isEqualTo(
            BitmapInfo(
                bitmap = mockSnapshot,
                isContextualImage = false,
                contentScale = fakeAlpha8ContentScale,
                alignment = fakeAlpha8Alignment
            )
        )
    }

    @Test
    fun `M fall back to untinted mask W resolveSemanticsPainter { no ALPHA_8 snapshot }`(forge: Forge) {
        // Given
        val (stubPainter, stubMask) = stubAlpha8Painter(forge)
        whenever(
            mockPainterSnapshotResolver.resolveSnapshot(
                stubMask,
                stubPainter,
                mockSemanticsNode,
                mockModifierInfo,
                fakeAlpha8ContentScale,
                mockInternalLogger
            )
        ) doReturn null

        // When
        val result = testedSemanticsUtils.resolveSemanticsPainter(
            mockSemanticsNode,
            ImagePrivacy.MASK_NONE,
            mockInternalLogger
        )

        // Then
        assertThat(result).isEqualTo(
            BitmapInfo(
                bitmap = stubMask,
                isContextualImage = false,
                contentScale = fakeAlpha8ContentScale,
                alignment = fakeAlpha8Alignment
            )
        )
    }

    @Test
    fun `M skip painter snapshot W resolveSemanticsPainter { MASK_ALL, ALPHA_8 content }`(forge: Forge) {
        // Given
        val (_, stubMask) = stubAlpha8Painter(forge)

        // When
        val result = testedSemanticsUtils.resolveSemanticsPainter(
            mockSemanticsNode,
            ImagePrivacy.MASK_ALL,
            mockInternalLogger
        )

        // Then
        assertThat(result?.bitmap).isSameAs(stubMask)
        verifyNoInteractions(mockPainterSnapshotResolver)
    }

    @RepeatedTest(REPEAT_COUNT)
    fun `M skip painter snapshot W resolveSemanticsPainter { MASK_LARGE_ONLY, contextual ALPHA_8 content }`(
        forge: Forge
    ) {
        // Given
        val (_, stubMask) = stubAlpha8Painter(forge, aLargeSidePx(forge), aSmallSidePx(forge))

        // When
        val result = testedSemanticsUtils.resolveSemanticsPainter(
            mockSemanticsNode,
            ImagePrivacy.MASK_LARGE_ONLY,
            mockInternalLogger
        )

        // Then
        assertThat(result)
            .isEqualTo(
                BitmapInfo(
                    bitmap = stubMask,
                    isContextualImage = true,
                    contentScale = fakeAlpha8ContentScale,
                    alignment = fakeAlpha8Alignment
                )
            )
        verifyNoInteractions(mockPainterSnapshotResolver)
    }

    @RepeatedTest(REPEAT_COUNT)
    fun `M return painter snapshot W resolveSemanticsPainter { MASK_LARGE_ONLY, small ALPHA_8 content }`(
        forge: Forge
    ) {
        // Given
        val mockSnapshot = mock<Bitmap>()
        val (stubPainter, stubMask) = stubAlpha8Painter(forge, aSmallSidePx(forge), aSmallSidePx(forge))
        whenever(
            mockPainterSnapshotResolver.resolveSnapshot(
                stubMask,
                stubPainter,
                mockSemanticsNode,
                mockModifierInfo,
                fakeAlpha8ContentScale,
                mockInternalLogger
            )
        ) doReturn mockSnapshot

        // When
        val result = testedSemanticsUtils.resolveSemanticsPainter(
            mockSemanticsNode,
            ImagePrivacy.MASK_LARGE_ONLY,
            mockInternalLogger
        )

        // Then
        assertThat(result?.bitmap).isSameAs(mockSnapshot)
        assertThat(result?.isContextualImage).isFalse()
    }

    @RepeatedTest(REPEAT_COUNT)
    fun `M return painter snapshot W resolveSemanticsPainter { MASK_NONE, contextual ALPHA_8 content }`(
        forge: Forge
    ) {
        // Given
        val mockSnapshot = mock<Bitmap>()
        val (stubPainter, stubMask) = stubAlpha8Painter(forge, aLargeSidePx(forge), aSmallSidePx(forge))
        whenever(
            mockPainterSnapshotResolver.resolveSnapshot(
                stubMask,
                stubPainter,
                mockSemanticsNode,
                mockModifierInfo,
                fakeAlpha8ContentScale,
                mockInternalLogger
            )
        ) doReturn mockSnapshot

        // When
        val result = testedSemanticsUtils.resolveSemanticsPainter(
            mockSemanticsNode,
            ImagePrivacy.MASK_NONE,
            mockInternalLogger
        )

        // Then
        assertThat(result?.bitmap).isSameAs(mockSnapshot)
        assertThat(result?.isContextualImage).isTrue()
    }

    @Test
    fun `M return painter snapshot W resolveSemanticsPainter { bitmap painter }`(forge: Forge) {
        // Given
        val mockSnapshot = mock<Bitmap>()
        val fakeBitmap = stubImagePainter(
            PainterKind.LOCAL_BITMAP,
            aSmallSidePx(forge),
            aSmallSidePx(forge)
        )
        val stubPainter = checkNotNull(mockReflectionUtils.getLocalImagePainter(mockModifier))
        whenever(
            mockPainterSnapshotResolver.resolveSnapshot(
                fakeBitmap,
                stubPainter,
                mockSemanticsNode,
                mockModifierInfo,
                null,
                mockInternalLogger
            )
        ) doReturn mockSnapshot

        // When
        val result = testedSemanticsUtils.resolveSemanticsPainter(
            mockSemanticsNode,
            ImagePrivacy.MASK_NONE,
            mockInternalLogger
        )

        // Then
        assertThat(result?.bitmap).isSameAs(mockSnapshot)
    }

    @Test
    fun `M skip painter snapshot W resolveSemanticsPainter { MASK_ALL, bitmap painter }`(forge: Forge) {
        // Given
        val fakeBitmap = stubImagePainter(
            PainterKind.LOCAL_BITMAP,
            aSmallSidePx(forge),
            aSmallSidePx(forge)
        )

        // When
        val result = testedSemanticsUtils.resolveSemanticsPainter(
            mockSemanticsNode,
            ImagePrivacy.MASK_ALL,
            mockInternalLogger
        )

        // Then
        assertThat(result?.bitmap).isSameAs(fakeBitmap)
        verifyNoInteractions(mockPainterSnapshotResolver)
    }

    private fun aLargeSidePx(forge: Forge): Int =
        ceil(IMAGE_DIMEN_CONSIDERED_PII_IN_DP * fakeDensity).toInt() + forge.anInt(min = 0, max = 1000)

    private fun aSmallSidePx(forge: Forge): Int =
        forge.anInt(min = 1, max = ceil(IMAGE_DIMEN_CONSIDERED_PII_IN_DP * fakeDensity).toInt())

    private fun stubAlpha8Painter(
        forge: Forge,
        fakeWidthPx: Int = 0,
        fakeHeightPx: Int = 0
    ): Pair<VectorPainter, Bitmap> {
        val stubPainter = mock<VectorPainter>()
        val stubMask = mock<Bitmap> {
            on { config } doReturn Bitmap.Config.ALPHA_8
            on { width } doReturn fakeWidthPx
            on { height } doReturn fakeHeightPx
        }
        fakeAlpha8ContentScale = forge.anElementFrom(ContentScale.Crop, ContentScale.Fit, ContentScale.Inside)
        fakeAlpha8Alignment = forge.anElementFrom(Alignment.CenterStart, Alignment.TopCenter, Alignment.BottomEnd)
        whenever(mockReflectionUtils.getLocalImagePainter(mockModifier)) doReturn stubPainter
        whenever(mockReflectionUtils.getBitmapInVectorPainter(stubPainter)) doReturn stubMask
        whenever(mockReflectionUtils.getContentScale(mockModifier)) doReturn fakeAlpha8ContentScale
        whenever(mockReflectionUtils.getAlignment(mockModifier)) doReturn fakeAlpha8Alignment
        return stubPainter to stubMask
    }

    @RepeatedTest(REPEAT_COUNT)
    fun `M check layout availability W isNodePositionUnavailable { leaf at origin }`(
        @BoolForgery fakeIsAttached: Boolean,
        @BoolForgery fakeIsPlaced: Boolean,
        @IntForgery(min = 1, max = 1000) fakeWidth: Int,
        @IntForgery(min = 1, max = 1000) fakeHeight: Int
    ) {
        // Given
        val fakeBounds = rectOf(fakeWidth, fakeHeight)
        stubImageLeafAtOrigin(fakeBounds, stubAncestor(fakeBounds))
        whenever(mockLayoutInfo.isAttached) doReturn fakeIsAttached
        whenever(mockLayoutInfo.isPlaced) doReturn fakeIsPlaced

        // When
        val result = testedSemanticsUtils.isNodePositionUnavailable(mockSemanticsNode, isLeafNode = true)

        // Then
        assertThat(result).isEqualTo(!(fakeIsAttached && fakeIsPlaced))
    }

    @RepeatedTest(REPEAT_COUNT)
    fun `M keep leaf at origin unavailable W isNodePositionUnavailable { not a root-filling image }`(
        forge: Forge,
        @IntForgery(min = 1, max = 1000) fakeWidth: Int,
        @IntForgery(min = 1, max = 1000) fakeHeight: Int
    ) {
        // Given
        val fakeMismatch = forge.aValueFrom(RootImageMismatch::class.java)
        val fakeBounds = if (fakeMismatch == RootImageMismatch.EMPTY_BOUNDS) {
            Rect.Zero
        } else {
            rectOf(fakeWidth, fakeHeight)
        }
        stubImageLeafAtOrigin(
            fakeBounds,
            if (fakeMismatch == RootImageMismatch.NO_PARENT) null else stubAncestor(fakeBounds)
        )
        if (fakeMismatch == RootImageMismatch.OTHER_ROLE) {
            whenever(mockConfig.getOrNull(SemanticsProperties.Role)) doReturn
                forge.anElementFrom(Role.Button, Role.Checkbox, Role.Switch, Role.RadioButton, Role.Tab)
        }

        // When
        val result = testedSemanticsUtils.isNodePositionUnavailable(mockSemanticsNode, isLeafNode = true)

        // Then
        assertThat(result).isTrue()
    }

    @RepeatedTest(REPEAT_COUNT)
    fun `M skip full root image inside scroll container W isNodePositionUnavailable`(
        @BoolForgery fakeIsVertical: Boolean,
        @BoolForgery fakeIsActionOnly: Boolean,
        @IntForgery(min = 1, max = 100) fakeDimension: Int
    ) {
        // Given
        val fakeBounds = rectOf(fakeDimension, fakeDimension)
        val fakeScrollConfig = SemanticsConfiguration()
        if (fakeIsActionOnly) {
            fakeScrollConfig[SemanticsActions.ScrollBy] = AccessibilityAction(
                label = null,
                action = { _: Float, _: Float -> true }
            )
        } else {
            val fakeScrollKey = if (fakeIsVertical) {
                SemanticsProperties.VerticalScrollAxisRange
            } else {
                SemanticsProperties.HorizontalScrollAxisRange
            }
            fakeScrollConfig[fakeScrollKey] = ScrollAxisRange({ 0f }, { 1f }, false)
        }
        stubImageLeafAtOrigin(fakeBounds, stubAncestor(fakeBounds, fakeConfig = fakeScrollConfig))

        // When
        val result = testedSemanticsUtils.isNodePositionUnavailable(mockSemanticsNode, isLeafNode = true)

        // Then
        assertThat(result).isTrue()
    }

    @Test
    fun `M keep leaf at origin unavailable W isNodePositionUnavailable { fills its parent not the root }`(
        @IntForgery(min = 1, max = 1000) fakeWidth: Int,
        @IntForgery(min = 1, max = 1000) fakeHeight: Int
    ) {
        // Given
        val fakeBounds = rectOf(fakeWidth, fakeHeight)
        val fakeRoot = stubAncestor(rectOf(fakeWidth * 2, fakeHeight))
        stubImageLeafAtOrigin(fakeBounds, stubAncestor(fakeBounds, fakeRoot))

        // When
        val result = testedSemanticsUtils.isNodePositionUnavailable(mockSemanticsNode, isLeafNode = true)

        // Then
        assertThat(result).isTrue()
    }

    @Test
    fun `M skip full root image W isNodePositionUnavailable { scroll container above the parent }`(
        @IntForgery(min = 1, max = 100) fakeDimension: Int
    ) {
        // Given
        val fakeBounds = rectOf(fakeDimension, fakeDimension)
        val fakeScrollConfig = SemanticsConfiguration()
        fakeScrollConfig[SemanticsProperties.VerticalScrollAxisRange] = ScrollAxisRange({ 0f }, { 1f }, false)
        val fakeScrollContainer = stubAncestor(fakeBounds, fakeConfig = fakeScrollConfig)
        stubImageLeafAtOrigin(fakeBounds, stubAncestor(fakeBounds, fakeScrollContainer))

        // When
        val result = testedSemanticsUtils.isNodePositionUnavailable(mockSemanticsNode, isLeafNode = true)

        // Then
        assertThat(result).isTrue()
    }

    @Test
    fun `M skip full root image W isNodePositionUnavailable { image is a scroll container itself }`(
        @IntForgery(min = 1, max = 100) fakeDimension: Int
    ) {
        // Given
        val fakeBounds = rectOf(fakeDimension, fakeDimension)
        stubImageLeafAtOrigin(fakeBounds, stubAncestor(fakeBounds))
        whenever(mockConfig.contains(SemanticsProperties.VerticalScrollAxisRange)) doReturn true

        // When
        val result = testedSemanticsUtils.isNodePositionUnavailable(mockSemanticsNode, isLeafNode = true)

        // Then
        assertThat(result).isTrue()
    }

    @Test
    fun `M not resolve bounds W isNodePositionUnavailable { leaf at origin is not an image }`() {
        // Given
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset.Zero

        // When
        val result = testedSemanticsUtils.isNodePositionUnavailable(mockSemanticsNode, isLeafNode = true)

        // Then
        assertThat(result).isTrue()
        verify(mockSemanticsNode, never()).boundsInRoot
    }

    @RepeatedTest(REPEAT_COUNT)
    fun `M preserve nodes outside origin leaf guard W isNodePositionUnavailable`(
        @BoolForgery fakeIsLeaf: Boolean,
        @FloatForgery(min = 1f, max = 1000f) fakeX: Float,
        @FloatForgery(min = 1f, max = 1000f) fakeY: Float
    ) {
        // Given
        whenever(mockSemanticsNode.positionInRoot) doReturn if (fakeIsLeaf) Offset(fakeX, fakeY) else Offset.Zero

        // When
        val result = testedSemanticsUtils.isNodePositionUnavailable(mockSemanticsNode, isLeafNode = fakeIsLeaf)

        // Then
        assertThat(result).isFalse()
    }

    @ParameterizedTest(name = "{index} (overflowValue: {0}, expectedMode: {1})")
    @MethodSource("truncationModeMappings")
    fun `M return correct truncation mode W resolveTextLayoutInfo`(
        overflowValue: Any?,
        expectedMode: MobileSegment.TruncationMode?,
        forge: Forge
    ) {
        // Given
        setupTextLayoutMocks(forge)
        if (overflowValue != null) {
            whenever(mockReflectionUtils.isTextStringSimpleElement(mockModifier)) doReturn true
            whenever(mockReflectionUtils.getTextStringSimpleElementOverflow(mockModifier)) doReturn overflowValue
        }

        // When
        val result = requireNotNull(testedSemanticsUtils.resolveTextLayoutInfo(mockSemanticsNode, mockInternalLogger))

        // Then
        assertThat(result.textOverflow).isEqualTo(expectedMode)
    }

    private fun rectOf(width: Int, height: Int) = Rect(0f, 0f, width.toFloat(), height.toFloat())

    private fun stubImageLeafAtOrigin(fakeBounds: Rect, fakeParent: SemanticsNode?) {
        whenever(mockSemanticsNode.positionInRoot) doReturn Offset.Zero
        whenever(mockSemanticsNode.boundsInRoot) doReturn fakeBounds
        whenever(mockSemanticsNode.parent) doReturn fakeParent
        whenever(mockLayoutInfo.isAttached) doReturn true
        whenever(mockLayoutInfo.isPlaced) doReturn true
        whenever(mockConfig.getOrNull(SemanticsProperties.Role)) doReturn Role.Image
    }

    private fun stubAncestor(
        fakeBounds: Rect,
        fakeParent: SemanticsNode? = null,
        fakeConfig: SemanticsConfiguration = SemanticsConfiguration()
    ): SemanticsNode = mock {
        on { boundsInRoot } doReturn fakeBounds
        on { config } doReturn fakeConfig
        on { parent } doReturn fakeParent
    }

    private fun stubImagePainter(kind: PainterKind, fakeWidth: Int, fakeHeight: Int): Bitmap {
        val mockBitmap = mock<Bitmap> {
            on { width } doReturn fakeWidth
            on { height } doReturn fakeHeight
        }
        when (kind) {
            PainterKind.LOCAL_BITMAP -> {
                val mockPainter = mock<BitmapPainter>()
                whenever(mockReflectionUtils.getLocalImagePainter(mockModifier)) doReturn mockPainter
                whenever(mockReflectionUtils.getBitmapInBitmapPainter(mockPainter)) doReturn mockBitmap
            }

            PainterKind.LOCAL_VECTOR -> {
                val mockPainter = mock<VectorPainter>()
                whenever(mockReflectionUtils.getLocalImagePainter(mockModifier)) doReturn mockPainter
                whenever(mockReflectionUtils.getBitmapInVectorPainter(mockPainter)) doReturn mockBitmap
            }

            PainterKind.ASYNC -> {
                val mockPainter = mock<BitmapPainter>()
                whenever(mockReflectionUtils.getAsyncImagePainter(mockSemanticsNode)) doReturn mockPainter
                whenever(mockReflectionUtils.getBitmapInBitmapPainter(mockPainter)) doReturn mockBitmap
            }
        }
        return mockBitmap
    }

    internal enum class PainterKind {
        LOCAL_BITMAP,
        LOCAL_VECTOR,
        ASYNC
    }

    internal enum class RootImageMismatch {
        OTHER_ROLE,
        EMPTY_BOUNDS,
        NO_PARENT
    }

    companion object {
        // Material type scale defaults stay structured; heavier weights, italics and wide spacing do not.
        @JvmStatic
        fun textStyles(): List<Arguments> = listOf(
            Arguments.of(TextStyle(fontWeight = FontWeight.Normal), false),
            Arguments.of(TextStyle(fontWeight = FontWeight.Medium, letterSpacing = 0.5.sp), false),
            Arguments.of(TextStyle(lineHeight = 24.sp, letterSpacing = (-0.25).sp), false),
            Arguments.of(TextStyle(fontSize = 16.sp, letterSpacing = 0.03.em), false),
            Arguments.of(TextStyle(fontWeight = FontWeight.SemiBold), true),
            Arguments.of(TextStyle(fontWeight = FontWeight.Light), true),
            Arguments.of(TextStyle(fontStyle = FontStyle.Italic), true),
            Arguments.of(TextStyle(letterSpacing = 1.25.sp), true),
            Arguments.of(TextStyle(fontSize = 16.sp, letterSpacing = 0.1.em), true),
            Arguments.of(TextStyle(textDecoration = TextDecoration.Underline), true)
        )

        /**
         * Minimum rect span (in pixels) that guarantees a non-zero GlobalBounds dimension after
         * dividing by the maximum possible fakeDensity (10f). Without this guard,
         * `(rightPos - leftPos) / density` can truncate to 0L, causing `isGlobalBoundsValid` to
         * return false and `resolveBackgroundInfo` to return an empty list, which causes
         * `result.single()` to throw NoSuchElementException.
         * 11px / 10f = 1.1 → toLong() = 1 > 0, so 11 is the minimum safe span.
         */
        private const val MIN_VISIBLE_PX = 11

        /** Repetitions that make forged booleans and enums reach each branch of a guard in practice. */
        private const val REPEAT_COUNT = 32

        /**
         * Constant representing an unknown/unsupported TextOverflow Int value.
         * Used in tests to verify behavior when encountering unknown overflow modes.
         */
        private const val UNKNOWN_TEXT_OVERFLOW_ORDINAL = 99

        /** Creates actual boxed overflow values, including modes absent from the compile-time Compose version. */
        private fun boxedTextOverflow(value: Int): Any =
            TextOverflow::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
                .newInstance(value)

        /**
         * Unrelated object that must not be inspected as a boxed TextOverflow.
         * Used to verify that unexpected overflow types remain unsupported.
         */
        private class MockOverflowWithoutValueField {
            override fun toString() = "MockOverflowWithoutValueField"
        }

        @JvmStatic
        fun truncationModeMappings(): Stream<Arguments> {
            return Stream.of(
                // Int values (unboxed value class)
                Arguments.of(SemanticsUtils.TEXT_OVERFLOW_CLIP, MobileSegment.TruncationMode.CLIP),
                Arguments.of(SemanticsUtils.TEXT_OVERFLOW_ELLIPSE, MobileSegment.TruncationMode.TAIL),
                Arguments.of(SemanticsUtils.TEXT_OVERFLOW_VISIBLE, null),
                Arguments.of(
                    SemanticsUtils.TEXT_OVERFLOW_ELLIPSIS_START,
                    MobileSegment.TruncationMode.HEAD
                ),
                Arguments.of(
                    SemanticsUtils.TEXT_OVERFLOW_ELLIPSIS_MIDDLE,
                    MobileSegment.TruncationMode.MIDDLE
                ),
                // Actual boxed TextOverflow value class instances
                Arguments.of(
                    boxedTextOverflow(SemanticsUtils.TEXT_OVERFLOW_CLIP),
                    MobileSegment.TruncationMode.CLIP
                ),
                Arguments.of(
                    boxedTextOverflow(SemanticsUtils.TEXT_OVERFLOW_ELLIPSE),
                    MobileSegment.TruncationMode.TAIL
                ),
                Arguments.of(
                    boxedTextOverflow(SemanticsUtils.TEXT_OVERFLOW_VISIBLE),
                    null
                ),
                Arguments.of(
                    boxedTextOverflow(SemanticsUtils.TEXT_OVERFLOW_ELLIPSIS_START),
                    MobileSegment.TruncationMode.HEAD
                ),
                Arguments.of(
                    boxedTextOverflow(SemanticsUtils.TEXT_OVERFLOW_ELLIPSIS_MIDDLE),
                    MobileSegment.TruncationMode.MIDDLE
                ),
                // Edge cases
                Arguments.of(UNKNOWN_TEXT_OVERFLOW_ORDINAL, null), // Unknown/unsupported overflow mode
                Arguments.of("unexpected_type", null), // Unexpected overflow type (triggers logUnknownOverflowType)
                Arguments.of(
                    MockOverflowWithoutValueField(),
                    null
                ), // Unexpected type without a value field
                Arguments.of(null, null) // No overflow modifier
            )
        }
    }

    private fun rectToBounds(rect: Rect, density: Float): GlobalBounds {
        val width = ((rect.right - rect.left) / density).toLong()
        val height = ((rect.bottom - rect.top) / density).toLong()
        val x = (rect.left / density).toLong()
        val y = (rect.top / density).toLong()
        return GlobalBounds(x, y, width, height)
    }
}
