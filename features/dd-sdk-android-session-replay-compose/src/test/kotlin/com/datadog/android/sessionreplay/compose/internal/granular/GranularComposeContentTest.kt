/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import android.view.View
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.InspectableValue
import androidx.compose.ui.platform.ValueElement
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedChild
import com.datadog.android.internal.sessionreplay.composition.CapturedHorizontalAlignment
import com.datadog.android.internal.sessionreplay.composition.CapturedModifier
import com.datadog.android.internal.sessionreplay.composition.CapturedTruncationMode
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.compose.internal.mappers.semantics.TextLayoutInfo
import com.datadog.android.sessionreplay.compose.test.elmyr.SessionReplayComposeForgeConfigurator
import com.datadog.android.sessionreplay.internal.composition.CompositionHostDecomposeResult
import com.datadog.android.sessionreplay.model.MobileSegment
import com.datadog.android.sessionreplay.utils.ColorStringFormatter
import com.datadog.android.sessionreplay.utils.DefaultColorStringFormatter
import com.datadog.android.sessionreplay.utils.GlobalBounds
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import androidx.compose.ui.geometry.Rect as ComposeRect

@Extensions(ExtendWith(MockitoExtension::class), ExtendWith(ForgeExtension::class))
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(SessionReplayComposeForgeConfigurator::class)
internal class GranularComposeContentTest : GranularComposeTestFixture() {
    @Test
    fun `M retain text backgrounds and descendants W decompose()`(@StringForgery fakeText: String) {
        // Given
        val child = node(bounds = GlobalBounds(40, 50, 10, 10))
        val parent = node(listOf(child))
        scene(parent)
        text(parent, fakeText)
        val stubBackground: Modifier = mock()
        val stubBackgroundInfo: ModifierInfo = mock { on { modifier } doReturn stubBackground }
        whenever(parent.layoutInfo.getModifierInfo()).thenReturn(listOf(stubBackgroundInfo))
        whenever(mockReflectionUtils.isBackgroundElement(stubBackground)).thenReturn(true)
        whenever(
            mockSemanticsUtils.resolveBackgroundColor(
                argThat<List<ModifierInfo>> {
                    contains(stubBackgroundInfo)
                }
            )
        )
            .thenReturn(Color.Red.value.toLong())

        // When
        val result = testedDecomposer.decompose(mockHost, request(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS))

        // Then
        val captured = checkNotNull(result)
        assertThat(captured.nodes).hasSize(2)
        val textLayer = captured.nodes.single { it.bounds == CapturedBounds(10, 20, 30, 40) }
        assertThat(textLayer.children).hasSize(3)
        val shape = captured.wireframes.filterIsInstance<CapturedWireframe.Shape>().single()
        val text = captured.wireframes.filterIsInstance<CapturedWireframe.Text>().single()
        assertThat(
            textLayer.children
        ).startsWith(CapturedChild.Wireframe(shape.identity), CapturedChild.Wireframe(text.identity))
        assertThat(text.text).isEqualTo(fakeText)
        assertThat(textLayer.children.last()).isInstanceOf(CapturedChild.Layer::class.java)
    }

    @ParameterizedTest
    @CsvSource("false,true", "true,false", "false,false")
    fun `M skip unavailable geometry before resolving bounds W decompose()`(
        fakeAttached: Boolean,
        fakePlaced: Boolean
    ) {
        // Given
        val child = node()
        scene(child)
        whenever(child.layoutInfo.isAttached).thenReturn(fakeAttached)
        whenever(child.layoutInfo.isPlaced).thenReturn(fakePlaced)

        // When
        val result = testedDecomposer.decompose(mockHost, request())

        // Then
        assertThat(result).isNull()
        assertThat(fakeIsIncompatible.get()).isFalse()
        verify(mockSemanticsUtils, never()).resolveInnerBounds(eq(child), any())
    }

    @Test
    fun `M retain placed content at origin W decompose()`() {
        // Given
        val child = node(bounds = GlobalBounds(0, 0, 50, 20))
        whenever(child.positionInRoot).thenReturn(Offset.Zero)
        whenever(child.boundsInRoot).thenReturn(ComposeRect(0f, 0f, 100f, 40f))
        scene(child)

        // When
        val result = testedDecomposer.decompose(mockHost, request())

        // Then
        val captured = checkNotNull(result)
        assertThat(captured.nodes.single().bounds).isEqualTo(CapturedBounds(0, 0, 50, 20))
    }

    @Test
    fun `M resolve a direct Compose root host W canDecompose() + decompose()`() {
        // Given - a window-root AndroidComposeView is itself the Compose root, not an AbstractComposeView.
        val stubRootHost = mock<View>(extraInterfaces = arrayOf(RootForTest::class))
        val fakeRoot = node(listOf(node()))
        whenever(mockSemanticsUtils.findRootSemanticsNode(stubRootHost)).thenReturn(fakeRoot)

        // When
        val recognized = testedDecomposer.canDecompose(stubRootHost)
        val result = testedDecomposer.decompose(stubRootHost, request())

        // Then
        assertThat(recognized).isTrue()
        assertThat(result).isNotNull()
    }

    @Test
    fun `M inspect modifiers and children once W decompose() { nonterminal container }`() {
        // Given
        val parent = node(listOf(node()))
        scene(parent)

        // When
        val result = testedDecomposer.decompose(mockHost, request())

        // Then
        assertThat(result).isNotNull()
        verify(parent.layoutInfo).getModifierInfo()
        verify(parent).children
    }

    @Test
    fun `M refresh children W decompose() { subsequent capture }`() {
        // Given
        val firstChild = node()
        val secondChild = node()
        val parent = node(listOf(firstChild))
        scene(parent)

        // When
        val first = testedDecomposer.decompose(mockHost, request())
        whenever(parent.children).thenReturn(listOf(firstChild, secondChild))
        val second = testedDecomposer.decompose(mockHost, request())

        // Then
        assertThat(checkNotNull(first).nodes).hasSize(2)
        assertThat(checkNotNull(second).nodes).hasSize(3)
        verify(parent.layoutInfo, times(2)).getModifierInfo()
    }

    @Test
    fun `M preserve every static opacity W decompose()`() {
        // Given
        val child = node()
        scene(child)
        // Text keeps the node structural; a childless leaf with nothing resolved is pixel-captured instead.
        text(child, forge.anAlphabeticalString())
        val modifiers = listOf(0.5f, 1f, 0.5f).map { alpha ->
            val modifier: ModifierInfo = mock()
            whenever(modifier.modifier).thenReturn(FakeGraphicsLayer(alpha))
            modifier
        }
        whenever(child.layoutInfo.getModifierInfo()).thenReturn(modifiers)

        // When
        val result = testedDecomposer.decompose(mockHost, request())

        // Then
        val captured = checkNotNull(result)
        assertThat(captured.nodes.single().modifiers)
            .containsExactly(CapturedModifier.Opacity(0.5), CapturedModifier.Opacity(0.5))
    }

    @ParameterizedTest
    @CsvSource("LEFT,CLIP", "CENTER,TAIL", "RIGHT,HEAD", "RIGHT,MIDDLE")
    fun `M preserve resolved text style W decompose()`(
        fakeAlignment: CapturedHorizontalAlignment,
        fakeTruncation: CapturedTruncationMode,
        @StringForgery fakeText: String
    ) {
        // Given
        val child = node()
        scene(child)
        val initial = text(child, fakeText)
        val layout = initial.copy(
            fontFamily = FontFamily.Serif,
            textAlign = when (fakeAlignment) {
                CapturedHorizontalAlignment.LEFT -> TextAlign.Left
                CapturedHorizontalAlignment.CENTER -> TextAlign.Center
                CapturedHorizontalAlignment.RIGHT -> TextAlign.Right
            },
            textOverflow = MobileSegment.TruncationMode.valueOf(fakeTruncation.name)
        )
        whenever(mockSemanticsUtils.resolveTextLayoutInfo(eq(child), any(), any(), anyOrNull())).thenReturn(layout)

        // When
        val result = testedDecomposer.decompose(mockHost, request())

        // Then
        val captured = checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Text>().single()
        assertThat(captured.textStyle.family).isEqualTo("serif")
        assertThat(captured.textStyle.size).isEqualTo(layout.fontSize)
        assertThat(captured.textStyle.truncationMode).isEqualTo(fakeTruncation)
        assertThat(captured.textPosition?.alignment?.horizontal).isEqualTo(fakeAlignment)
    }

    @ParameterizedTest
    @CsvSource("false,true", "false,false", "true,true")
    fun `M position text inside padding W decompose() { retain layer bounds and editable geometry }`(
        fakeEditable: Boolean,
        fakeAttached: Boolean
    ) {
        // Given: recorded Shopist tag geometry, with 8dp padding around the actual label.
        val fakeOuter = GlobalBounds(16, 588, 93, 32)
        val fakeContent = GlobalBounds(24, 596, 77, 16)
        val stubText = node(bounds = fakeOuter)
        scene(stubText)
        whenever(mockSemanticsUtils.resolveTextBounds(eq(stubText), any()))
            .thenReturn(if (fakeAttached) fakeContent else null)
        whenever(mockSemanticsUtils.isEditable(stubText)).thenReturn(fakeEditable)
        whenever(mockSemanticsUtils.resolveTextLayoutInfo(eq(stubText), any(), any(), anyOrNull()))
            .thenReturn(TextLayoutInfo("Coco Chanel", Color.Black.value, 14, FontFamily.SansSerif))

        // When
        val result = checkNotNull(testedDecomposer.decompose(mockHost, request()))

        // Then
        val text = result.wireframes.single() as CapturedWireframe.Text
        val expected = if (fakeEditable || !fakeAttached) fakeOuter else fakeContent
        assertThat(text.bounds).isEqualTo(CapturedBounds(expected.x, expected.y, expected.width, expected.height))
        assertThat(result.nodes.single().bounds).isEqualTo(CapturedBounds(16, 588, 93, 32))
        assertThat(text.textPosition?.alignment?.horizontal).isEqualTo(CapturedHorizontalAlignment.LEFT)
        if (fakeEditable) verify(mockSemanticsUtils, never()).resolveTextBounds(any(), any())
    }

    @Test
    fun `M retain padded background bounds and paint border after content W decompose()`() {
        // Given
        val stubText = node()
        text(stubText, "No Recents")
        val stubContainer = node(listOf(stubText), bounds = GlobalBounds(0, 20, 360, 105))
        scene(stubContainer)
        val stubBackground: Modifier = mock()
        val stubBackgroundInfo: ModifierInfo = mock { on { modifier } doReturn stubBackground }
        val stubBorderInfo: ModifierInfo = mock {
            on { modifier } doReturn FakeGraphicsLayerModifier(mapOf("width" to 1.dp, "color" to Color.Red), "border")
        }
        val fakeModifiers = listOf(stubBorderInfo, stubBackgroundInfo)
        whenever(stubContainer.layoutInfo.getModifierInfo()).thenReturn(fakeModifiers)
        whenever(mockReflectionUtils.isBackgroundElement(stubBackground)).thenReturn(true)
        val fakeDrawingBounds = GlobalBounds(16, 36, 328, 150)
        fakeModifiers.forEach {
            whenever(mockSemanticsUtils.resolveModifierBounds(eq(stubContainer), eq(it), any()))
                .thenReturn(fakeDrawingBounds)
        }
        whenever(mockSemanticsUtils.resolveBackgroundColor(listOf(stubBackgroundInfo)))
            .thenReturn(Color.Gray.value.toLong())

        // When
        val result = checkNotNull(
            testedDecomposer.decompose(mockHost, request(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS))
        )

        // Then
        val backgroundShape = result.wireframes.first() as CapturedWireframe.Shape
        val textWireframe = result.wireframes[1] as CapturedWireframe.Text
        val borderShape = result.wireframes.last() as CapturedWireframe.Shape
        assertThat(backgroundShape.bounds).isEqualTo(CapturedBounds(16, 36, 328, 150))
        assertThat(textWireframe.text).isEqualTo("No Recents")
        assertThat(borderShape.bounds).isEqualTo(backgroundShape.bounds)
        assertThat(borderShape.border?.width).isEqualTo(1L)
        assertThat(borderShape.border?.color).isEqualTo("#ff0000ff")
        val parent = result.nodes.last()
        assertThat(parent.children.first().identity).isEqualTo(backgroundShape.identity)
        assertThat(parent.children.last().identity).isEqualTo(borderShape.identity)
    }

    @Test
    fun `M preserve text size and color W decompose() { adjacent text shares and changes styles }`() {
        // Given
        val fakeText = TextLayoutInfo("First", Color.Blue.value, 12L, null)
        val fakeTexts = listOf(
            fakeText,
            fakeText.copy(text = "Second"),
            fakeText.copy(text = "Third", color = Color.Red.value),
            fakeText.copy(text = "Fourth", fontSize = 18L),
            fakeText.copy(text = "Fifth")
        )
        val fakeNodes = fakeTexts.map { info ->
            node().also {
                whenever(mockSemanticsUtils.resolveTextLayoutInfo(eq(it), any(), any(), anyOrNull())).thenReturn(info)
            }
        }
        scene(*fakeNodes.toTypedArray())

        // When
        val result = testedDecomposer.decompose(mockHost, request(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS))

        // Then
        val texts = checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Text>()
        assertThat(texts.map { it.text }).isEqualTo(fakeTexts.map { it.text })
        assertThat(texts.map { it.textStyle.size }).containsExactly(12L, 12L, 12L, 18L, 12L)
        val blue = DefaultColorStringFormatter.formatColorAsHexString(Color.Blue.toArgb())
        val red = DefaultColorStringFormatter.formatColorAsHexString(Color.Red.toArgb())
        assertThat(texts.map { it.textStyle.color }).containsExactly(blue, blue, red, blue, blue)
    }

    @Test
    fun `M resolve colors afresh W decompose() { capture changes with repeated styles }`(
        @StringForgery fakeTextValue: String
    ) {
        // Given
        val fakeText = TextLayoutInfo(fakeTextValue, Color.Blue.value, 12L, null)
        val fakeNodes = List(2) { node() }
        fakeNodes.forEach { node ->
            whenever(mockSemanticsUtils.resolveTextLayoutInfo(eq(node), any(), any(), anyOrNull())).thenReturn(fakeText)
        }
        scene(*fakeNodes.toTypedArray())
        val mockFormatter: ColorStringFormatter = mock()
        whenever(mockFormatter.formatColorAndAlphaAsHexString(any(), any())).thenReturn("first", "second")
        val testedDecomposer = GranularComposeDecomposer(
            semanticsUtils = mockSemanticsUtils,
            reflectionUtils = mockReflectionUtils,
            colorStringFormatter = mockFormatter,
            isIncompatible = fakeIsIncompatible
        )

        // When
        val first = testedDecomposer.decompose(mockHost, request())
        val second = testedDecomposer.decompose(mockHost, request())

        // Then
        assertThat(textColors(first)).containsExactly("first", "first")
        assertThat(textColors(second)).containsExactly("second", "second")
    }

    @Test
    fun `M report handled reflection warnings through request logger W decompose()`(
        @StringForgery fakeMessage: String
    ) {
        // Given
        val child = node()
        scene(child)
        val layout = text(child, fakeMessage)
        whenever(mockSemanticsUtils.resolveTextLayoutInfo(eq(child), any(), any(), anyOrNull())).thenAnswer {
            val logger = it.getArgument<InternalLogger>(1)
            logger.log(InternalLogger.Level.WARN, InternalLogger.Target.TELEMETRY, { fakeMessage }, onlyOnce = true)
            layout
        }

        // When
        val result = testedDecomposer.decompose(mockHost, request())

        // Then
        assertThat(result).isNotNull()
        mockLogger.verifyLog(InternalLogger.Level.WARN, InternalLogger.Target.TELEMETRY, fakeMessage, onlyOnce = true)
        assertThat(fakeIsIncompatible.get()).isFalse()
    }

    private fun textColors(result: CompositionHostDecomposeResult?): List<String> =
        checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Text>().map { it.textStyle.color }

    private class FakeGraphicsLayer(private val alpha: Float) : Modifier.Element, InspectableValue {
        override val nameFallback: String = "graphicsLayer"
        override val valueOverride: Any? = null
        override val inspectableElements: Sequence<ValueElement> get() = sequenceOf(ValueElement("alpha", alpha))
    }
}
