/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import com.datadog.android.internal.sessionreplay.composition.CapturedModifier
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.TouchPrivacy
import com.datadog.android.sessionreplay.compose.internal.data.BitmapInfo
import com.datadog.android.sessionreplay.compose.internal.mappers.semantics.TextLayoutInfo
import com.datadog.android.sessionreplay.compose.test.elmyr.SessionReplayComposeForgeConfigurator
import com.datadog.android.sessionreplay.internal.composition.CompositionHostDecomposeResult
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCapture
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCaptureSink
import com.datadog.android.sessionreplay.internal.composition.PixelCaptureKind
import com.datadog.android.sessionreplay.internal.recorder.obfuscator.StringObfuscator
import com.datadog.android.sessionreplay.utils.GlobalBounds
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
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import androidx.compose.ui.geometry.Rect as ComposeRect

@Extensions(ExtendWith(MockitoExtension::class), ExtendWith(ForgeExtension::class))
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(SessionReplayComposeForgeConfigurator::class)
internal class GranularComposePrivacyTest : GranularComposeTestFixture() {
    @ParameterizedTest
    @CsvSource(
        "MASK_ALL,false",
        "MASK_ALL,true",
        "MASK_ALL_INPUTS,false",
        "MASK_ALL_INPUTS,true",
        "MASK_SENSITIVE_INPUTS,false",
        "MASK_SENSITIVE_INPUTS,true"
    )
    fun `M apply effective text privacy W decompose()`(
        fakePrivacy: TextAndInputPrivacy,
        fakeInput: Boolean,
        @StringForgery(regex = "[a-zA-Z]{16}") fakeText: String
    ) {
        // Given
        val child = node(input = fakeInput)
        scene(child)
        text(child, fakeText)
        val expected = if (fakeInput && fakePrivacy != TextAndInputPrivacy.MASK_SENSITIVE_INPUTS) {
            "***"
        } else if (fakePrivacy == TextAndInputPrivacy.MASK_ALL) {
            StringObfuscator.getStringObfuscator().obfuscate(fakeText)
        } else {
            fakeText
        }

        // When
        val result = testedDecomposer.decompose(mockHost, request(fakePrivacy))

        // Then
        val captured = checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Text>().single()
        assertThat(captured.text).isEqualTo(expected)
        if (fakePrivacy == TextAndInputPrivacy.MASK_ALL ||
            (fakeInput && fakePrivacy == TextAndInputPrivacy.MASK_ALL_INPUTS)
        ) {
            assertThat(captured.text).doesNotContain(fakeText)
        }
    }

    @ParameterizedTest
    @CsvSource("false,MASK_ALL", "true,MASK_ALL", "false,MASK_SENSITIVE_INPUTS", "true,MASK_SENSITIVE_INPUTS")
    fun `M inherit Compose overrides without affecting siblings W decompose()`(
        fakeRootOverride: Boolean,
        fakePrivacy: TextAndInputPrivacy,
        @StringForgery(regex = "[a-zA-Z]{16}") fakeText: String
    ) {
        // Given
        val descendant = node()
        val sibling = node()
        val parent = node(listOf(descendant))
        val root = scene(parent, sibling)
        text(descendant, fakeText)
        text(sibling, fakeText)
        whenever(mockSemanticsUtils.getTextAndInputPrivacyOverride(if (fakeRootOverride) root else parent))
            .thenReturn(fakePrivacy)
        val globalPrivacy = if (fakePrivacy == TextAndInputPrivacy.MASK_ALL) {
            TextAndInputPrivacy.MASK_SENSITIVE_INPUTS
        } else {
            TextAndInputPrivacy.MASK_ALL
        }
        val masked = StringObfuscator.getStringObfuscator().obfuscate(fakeText)
        val inherited = if (fakePrivacy == TextAndInputPrivacy.MASK_ALL) masked else fakeText
        val siblingText = if (fakeRootOverride) {
            inherited
        } else if (globalPrivacy ==
            TextAndInputPrivacy.MASK_ALL
        ) {
            masked
        } else {
            fakeText
        }

        // When
        val result = testedDecomposer.decompose(mockHost, request(globalPrivacy))

        // Then
        val texts = checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Text>().map { it.text }
        assertThat(texts).containsExactly(inherited, siblingText)
    }

    @ParameterizedTest
    @EnumSource(TouchPrivacy::class)
    fun `M return touch overrides in screen pixels W decompose()`(fakePrivacy: TouchPrivacy) {
        // Given
        val child = node()
        scene(child)
        whenever(child.boundsInRoot).thenReturn(ComposeRect(10.25f, 20.75f, 40.25f, 60.75f))
        whenever(mockSemanticsUtils.getTouchPrivacyOverride(child)).thenReturn(fakePrivacy)
        doAnswer {
            val location = it.getArgument<IntArray>(0)
            location[0] = 100
            location[1] = 200
            null
        }.whenever(mockHost).getLocationOnScreen(any())

        // When
        val result = testedDecomposer.decompose(mockHost, request())

        // Then
        val captured = checkNotNull(result)
        assertThat(captured.touchOverrideAreas).containsExactlyEntriesOf(mapOf(Rect(110, 220, 141, 261) to fakePrivacy))
    }

    @ParameterizedTest
    @CsvSource("false,false", "true,false", "false,true", "true,true")
    fun `M retain HIDE precedence including visually hidden descendants W decompose()`(
        fakeReverseOrder: Boolean,
        fakeHidden: Boolean
    ) {
        // Given
        val hide = node()
        val show = node()
        whenever(mockSemanticsUtils.getTouchPrivacyOverride(hide)).thenReturn(TouchPrivacy.HIDE)
        whenever(mockSemanticsUtils.getTouchPrivacyOverride(show)).thenReturn(TouchPrivacy.SHOW)
        val parent = node(if (fakeReverseOrder) listOf(show, hide) else listOf(hide, show))
        scene(parent)
        whenever(mockSemanticsUtils.isNodeHidden(parent)).thenReturn(fakeHidden)

        // When
        val result = testedDecomposer.decompose(mockHost, request())

        // Then
        val captured = checkNotNull(result)
        assertThat(
            captured.touchOverrideAreas
        ).containsExactlyEntriesOf(mapOf(Rect(10, 20, 40, 60) to TouchPrivacy.HIDE))
        if (fakeHidden) {
            assertThat(
                captured.wireframes.single()
            ).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        }
    }

    @Test
    fun `M refresh Compose touch overrides without visual mapping W readTouchOverrideAreas()`() {
        // Given
        val child = node()
        scene(child)
        whenever(mockSemanticsUtils.getTouchPrivacyOverride(child)).thenReturn(TouchPrivacy.HIDE)

        // When
        val result = testedDecomposer.readTouchOverrideAreas(mockHost) { true }

        // Then
        assertThat(result).containsEntry(Rect(10, 20, 40, 60), TouchPrivacy.HIDE)
        verify(mockSemanticsUtils, never()).resolveTextLayoutInfo(eq(child), any(), any(), anyOrNull())
        assertThat(fakeIsIncompatible.get()).isFalse()
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M discard partial touch refresh W readTouchOverrideAreas() { cancellation }`(fakeAlreadyCancelled: Boolean) {
        // Given
        val first = node()
        val second = node()
        scene(first, second)
        var fakeContinue = !fakeAlreadyCancelled
        whenever(mockSemanticsUtils.getTouchPrivacyOverride(first)).thenAnswer {
            fakeContinue = false
            TouchPrivacy.HIDE
        }

        // When
        val result = testedDecomposer.readTouchOverrideAreas(mockHost) { fakeContinue }

        // Then
        assertThat(result).isNull()
        assertThat(fakeIsIncompatible.get()).isFalse()
        verify(mockSemanticsUtils, never()).getTouchPrivacyOverride(second)
    }

    @Test
    fun `M deny touch refresh after incompatibility W readTouchOverrideAreas()`() {
        // Given
        fakeIsIncompatible.set(true)

        // When
        val result = testedDecomposer.readTouchOverrideAreas(mockHost) { true }

        // Then
        assertThat(result).isNull()
        verify(mockSemanticsUtils, never()).findRootSemanticsNode(mockHost)
    }

    @Test
    fun `M retain touch overrides for large offscreen sibling groups W decompose()`() {
        // Given
        val children = List(32) { node(bounds = GlobalBounds(10, 1100, 20, 20)) }
        val first = children.first()
        whenever(first.boundsInRoot).thenReturn(ComposeRect(20f, 2200f, 60f, 2240f))
        whenever(mockSemanticsUtils.getTouchPrivacyOverride(first)).thenReturn(TouchPrivacy.HIDE)
        scene(*children.toTypedArray())

        // When
        val result = testedDecomposer.decompose(mockHost, request())

        // Then
        assertThat(checkNotNull(result).touchOverrideAreas).containsEntry(Rect(20, 2200, 60, 2240), TouchPrivacy.HIDE)
    }

    @Test
    fun `M mask editable and password text W decompose() { inherited and local privacy }`(
        @StringForgery(regex = "[a-zA-Z]{16}") fakeText: String
    ) {
        // Given
        val stubText = node()
        val stubInput = node()
        val stubPassword = node()
        val root = scene(stubText, stubInput, stubPassword)
        listOf(stubText, stubInput, stubPassword).forEach { text(it, fakeText) }
        whenever(
            mockSemanticsUtils.getTextAndInputPrivacyOverride(root)
        ).thenReturn(TextAndInputPrivacy.MASK_ALL_INPUTS)
        whenever(mockSemanticsUtils.isEditable(stubInput)).thenReturn(true)
        whenever(mockSemanticsUtils.isPassword(stubPassword)).thenReturn(true)

        // When
        val first = testedDecomposer.decompose(mockHost, request(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS))
        whenever(mockSemanticsUtils.getTextAndInputPrivacyOverride(stubText)).thenReturn(TextAndInputPrivacy.MASK_ALL)
        val second = testedDecomposer.decompose(mockHost, request(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS))

        // Then
        assertThat(textsOf(first)).containsExactly(fakeText, "***", "***")
        val masked = textsOf(second)
        assertThat(masked.first()).doesNotContain(fakeText)
        assertThat(masked.drop(1)).containsExactly("***", "***")
    }

    @Test
    fun `M retain the editable field background W decompose() { no text layout, masked input }`(
        @StringForgery fakeText: String
    ) {
        // Given
        val stubField = node()
        scene(stubField)
        whenever(mockSemanticsUtils.isEditable(stubField)).thenReturn(true)
        whenever(mockSemanticsUtils.editableText(stubField)).thenReturn(fakeText)
        val stubBackground: Modifier = mock()
        val stubBackgroundInfo: ModifierInfo = mock { on { modifier } doReturn stubBackground }
        whenever(stubField.layoutInfo.getModifierInfo()).thenReturn(listOf(stubBackgroundInfo))
        whenever(mockReflectionUtils.isBackgroundElement(stubBackground)).thenReturn(true)
        whenever(
            mockSemanticsUtils.resolveBackgroundColor(
                argThat<List<ModifierInfo>> {
                    contains(stubBackgroundInfo)
                }
            )
        )
            .thenReturn(Color.White.value.toLong())

        // When
        val result = testedDecomposer.decompose(mockHost, request(TextAndInputPrivacy.MASK_ALL_INPUTS))

        // Then
        val captured = checkNotNull(result)
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Shape>()).hasSize(1)
        val text = captured.wireframes.filterIsInstance<CapturedWireframe.Text>().single()
        assertThat(text.text).isEqualTo("***")
        // A 4dp start padding at the fixture's 2x screen density.
        assertThat(text.textPosition?.padding?.left).isEqualTo(8L)
        assertThat(captured.nodes.single().children.map { it.identity })
            .containsExactlyElementsOf(captured.wireframes.map { it.identity })
    }

    @Test
    fun `M register a source image capture W decompose() { image privacy permits it }`() {
        // Given
        val stubImage = node()
        scene(stubImage)
        stubSourceImage(stubImage, sourceBitmap())
        val fakeCaptures = mutableListOf<PendingPixelCapture>()

        // When
        val result = testedDecomposer.decompose(
            mockHost,
            request(pendingPixelCaptureSink = PendingPixelCaptureSink { fakeCaptures += it })
        )

        // Then
        assertThat(checkNotNull(result).wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
        assertThat(fakeCaptures.single().kind).isEqualTo(PixelCaptureKind.SOURCE_IMAGE)
        assertThat(fakeCaptures.single().skipsTextDetection).isFalse()
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M retain ownership of rendered painter pixels W decompose() { source image }`(fakeUnavailable: Boolean) {
        // Given
        val stubImage = node()
        scene(stubImage)
        val stubRendered = sourceBitmap()
        stubSourceImage(stubImage, stubRendered)
        val fakeCaptures = mutableListOf<PendingPixelCapture>()

        // When
        testedDecomposer.decompose(
            mockHost,
            request(
                pendingPixelCaptureSink = PendingPixelCaptureSink { fakeCaptures += it },
                // Source images keep their capture path when mixed content is unavailable.
                unclassifiedPixelCaptureUnavailableLabel = if (fakeUnavailable) "Image" else null
            )
        )

        // Then
        assertThat(fakeCaptures.single().bitmap).isSameAs(stubRendered)
        verify(stubRendered, never()).copy(any(), any())
        verify(stubRendered, never()).recycle()
    }

    @Test
    fun `M apply the current image privacy W decompose() { source captured previously }`() {
        // Given
        val stubImage = node()
        scene(stubImage)
        stubSourceImage(stubImage, sourceBitmap())
        val fakeCaptures = mutableListOf<PendingPixelCapture>()
        val fakeRequest = request(pendingPixelCaptureSink = PendingPixelCaptureSink { fakeCaptures += it })
        testedDecomposer.decompose(mockHost, fakeRequest)
        assertThat(fakeCaptures).hasSize(1)
        fakeCaptures.clear()

        // When
        whenever(mockSemanticsUtils.getImagePrivacyOverride(stubImage)).thenReturn(ImagePrivacy.MASK_ALL)
        val result = testedDecomposer.decompose(mockHost, fakeRequest)

        // Then
        assertThat(fakeCaptures).isEmpty()
        assertThat(checkNotNull(result).wireframes.single())
            .isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
    }

    @ParameterizedTest
    @ValueSource(strings = ["hidden", "password", "input", "image", "interop"])
    fun `M keep restricted descendants out of the parent raster W decompose()`(
        fakeRestriction: String,
        @StringForgery(regex = "[a-zA-Z]{16}") fakeText: String
    ) {
        // Given
        val stubChild = node()
        scene(drawingEffectNode(children = listOf(stubChild)))
        when (fakeRestriction) {
            "hidden" -> whenever(mockSemanticsUtils.isNodeHidden(stubChild)).thenReturn(true)
            "password" -> whenever(mockSemanticsUtils.isPassword(stubChild)).thenReturn(true)
            "input" -> {
                whenever(mockSemanticsUtils.hasInputState(stubChild)).thenReturn(true)
                whenever(mockSemanticsUtils.isEditable(stubChild)).thenReturn(true)
            }
            "image" -> {
                whenever(mockSemanticsUtils.isImage(stubChild)).thenReturn(true)
                whenever(mockSemanticsUtils.getImagePrivacyOverride(stubChild)).thenReturn(ImagePrivacy.MASK_ALL)
            }
            "interop" -> whenever(mockReflectionUtils.getInteropView(stubChild)).thenReturn(mock())
        }
        text(stubChild, fakeText)
        val fakeRasterizer = FakeComposeHostCaptureRasterizer()
        val testedDecomposer = GranularComposeDecomposer(
            semanticsUtils = mockSemanticsUtils,
            reflectionUtils = mockReflectionUtils,
            isIncompatible = fakeIsIncompatible,
            hostRasterizer = fakeRasterizer
        )
        val fakeCaptures = mutableListOf<PendingPixelCapture>()

        // When
        val result = testedDecomposer.decompose(
            mockHost,
            request(
                TextAndInputPrivacy.MASK_ALL_INPUTS,
                pendingPixelCaptureSink = PendingPixelCaptureSink { fakeCaptures += it }
            )
        )

        // Then
        assertThat(fakeRasterizer.callCount).isZero()
        assertThat(fakeCaptures).isEmpty()
        assertThat(textsOf(result)).doesNotContain(fakeText)
    }

    @ParameterizedTest
    @CsvSource("0,0,2", "20,1,1")
    fun `M keep protected siblings out of raster crops W decompose()`(
        fakeHiddenX: Long,
        fakeCaptureCount: Int,
        fakePlaceholderCount: Int
    ) {
        // Given
        val stubHidden = node(bounds = GlobalBounds(fakeHiddenX, 0, 10, 10))
        val stubDrawing = drawingEffectNode(bounds = GlobalBounds(0, 0, 10, 10))
        // The crop and its replay bounds both come from the drawn root rectangle, at the fixture's 2x density.
        whenever(stubDrawing.boundsInRoot).thenReturn(ComposeRect(0f, 0f, 20f, 20f))
        scene(stubDrawing, stubHidden)
        whenever(mockSemanticsUtils.isNodeHidden(stubHidden)).thenReturn(true)
        val fakeRasterizer = FakeComposeHostCaptureRasterizer()
        val testedDecomposer = GranularComposeDecomposer(
            semanticsUtils = mockSemanticsUtils,
            reflectionUtils = mockReflectionUtils,
            isIncompatible = fakeIsIncompatible,
            hostRasterizer = fakeRasterizer
        )
        val fakeCaptures = mutableListOf<PendingPixelCapture>()

        // When
        val result = testedDecomposer.decompose(
            mockHost,
            request(pendingPixelCaptureSink = PendingPixelCaptureSink { fakeCaptures += it })
        )

        // Then
        assertThat(fakeRasterizer.callCount).isEqualTo(fakeCaptureCount)
        assertThat(fakeCaptures).hasSize(fakeCaptureCount)
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.PrivacyPlaceholder>())
            .hasSize(fakePlaceholderCount)
    }

    @Test
    fun `M judge a raster by the nearest image privacy override W decompose() { override on an ancestor }`() {
        // Given
        val stubLeaf = node()
        val stubContainer = node(children = listOf(stubLeaf))
        whenever(mockSemanticsUtils.getImagePrivacyOverride(stubContainer)).thenReturn(ImagePrivacy.MASK_ALL)
        scene(stubContainer)
        val testedDecomposer = GranularComposeDecomposer(
            semanticsUtils = mockSemanticsUtils,
            reflectionUtils = mockReflectionUtils,
            isIncompatible = fakeIsIncompatible,
            hostRasterizer = FakeComposeHostCaptureRasterizer()
        )
        val fakeJudgedPrivacies = mutableListOf<ImagePrivacy>()

        // When
        testedDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = ImagePrivacy.MASK_NONE,
                pixelCapturePlaceholderLabelFor = { privacy, _ ->
                    fakeJudgedPrivacies += privacy
                    null
                }
            )
        )

        // Then
        assertThat(fakeJudgedPrivacies).isNotEmpty().allMatch { it == ImagePrivacy.MASK_ALL }
    }

    @Test
    fun `M emit a placeholder without drawing W decompose() { raster overlaps a stricter image override }`(
        @StringForgery fakeLabel: String
    ) {
        // Given
        val stubCandidate = node(bounds = GlobalBounds(0, 0, 10, 10))
        val stubStricter = node(bounds = GlobalBounds(5, 5, 10, 10))
        whenever(mockSemanticsUtils.getImagePrivacyOverride(stubStricter)).thenReturn(ImagePrivacy.MASK_ALL)
        scene(stubCandidate, stubStricter)
        val fakeRasterizer = FakeComposeHostCaptureRasterizer()
        val testedDecomposer = GranularComposeDecomposer(
            semanticsUtils = mockSemanticsUtils,
            reflectionUtils = mockReflectionUtils,
            isIncompatible = fakeIsIncompatible,
            hostRasterizer = fakeRasterizer
        )

        // When
        val result = testedDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = ImagePrivacy.MASK_NONE,
                pixelCapturePlaceholderLabelFor = { privacy, _ ->
                    fakeLabel.takeIf { privacy == ImagePrivacy.MASK_ALL }
                }
            )
        )

        // Then
        assertThat(fakeRasterizer.callCount).isZero()
        assertThat(checkNotNull(result).wireframes).noneMatch { it is CapturedWireframe.Pixel }
    }

    @Test
    fun `M capture the raster W decompose() { looser image override nested in a stricter one }`(
        @StringForgery fakeLabel: String
    ) {
        // Given
        val stubLeaf = node(bounds = GlobalBounds(10, 10, 40, 40))
        val stubContainer = node(children = listOf(stubLeaf), bounds = GlobalBounds(0, 0, 100, 100))
        whenever(mockSemanticsUtils.getImagePrivacyOverride(stubContainer)).thenReturn(ImagePrivacy.MASK_ALL)
        whenever(mockSemanticsUtils.getImagePrivacyOverride(stubLeaf)).thenReturn(ImagePrivacy.MASK_NONE)
        scene(stubContainer)
        val fakeRasterizer = FakeComposeHostCaptureRasterizer()
        val testedDecomposer = GranularComposeDecomposer(
            semanticsUtils = mockSemanticsUtils,
            reflectionUtils = mockReflectionUtils,
            isIncompatible = fakeIsIncompatible,
            hostRasterizer = fakeRasterizer
        )

        // When
        val result = testedDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = ImagePrivacy.MASK_NONE,
                pixelCapturePlaceholderLabelFor = { privacy, _ ->
                    fakeLabel.takeIf { privacy == ImagePrivacy.MASK_ALL }
                }
            )
        )

        // Then
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Pixel>()).hasSize(1)
    }

    @Test
    fun `M retain editable decoration and measured text W decompose() { decorated input }`() {
        // Given
        val stubIcon = node()
        val stubInnerText = node()
        val stubInput = node(listOf(stubIcon, stubInnerText))
        scene(stubInput)
        val mockCoordinates: LayoutCoordinates = mock()
        whenever(stubInnerText.layoutInfo.coordinates).thenReturn(mockCoordinates)
        whenever(mockSemanticsUtils.isEditable(stubInput)).thenReturn(true)
        whenever(mockSemanticsUtils.hasInputState(stubInput)).thenReturn(true)
        whenever(mockSemanticsUtils.isImage(stubIcon)).thenReturn(true)
        whenever(mockSemanticsUtils.resolveTextLayoutInfo(eq(stubInput), any(), any(), anyOrNull()))
            .thenReturn(TextLayoutInfo("compose", Color.Black.value, 16, FontFamily.SansSerif))
        whenever(stubInput.layoutInfo.density).thenReturn(Density(3f, 1.3f))
        val fakeRasterizer = FakeComposeHostCaptureRasterizer()
        val testedDecomposer = GranularComposeDecomposer(
            semanticsUtils = mockSemanticsUtils,
            reflectionUtils = mockReflectionUtils,
            isIncompatible = fakeIsIncompatible,
            hostRasterizer = fakeRasterizer,
            textRasterizer = ComposeTextRasterizer { _, _, _, _, _, _, _ -> error("Inputs must remain semantic") },
            editableCoordinatesResolver = { _, _ -> mockCoordinates }
        )

        // When
        val result = testedDecomposer.decompose(mockHost, request(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS))

        // Then - keep the icon subtree and align semantic input text to its own measured layout.
        val captured = checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Text>().single()
        assertThat(captured.text).isEqualTo("compose")
        assertThat(captured.textStyle.size).isEqualTo(21L)
        assertThat(checkNotNull(captured.textPosition?.padding).left).isZero()
        assertThat(result.wireframes.filterIsInstance<CapturedWireframe.PrivacyPlaceholder>()).hasSize(1)
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @ParameterizedTest
    @CsvSource("true,false,1", "false,false,3", "true,true,2")
    fun `M inherit privacy without semantic probes W decompose() { synthetic layout wrapper }`(
        fakeSingleChild: Boolean,
        fakeDecorated: Boolean,
        fakeExpectedLayers: Int
    ) {
        // Given
        val stubImages = List(if (fakeSingleChild) 1 else 2) { node() }
        val stubWrapper = node(stubImages)
        val root = scene(stubWrapper)
        if (fakeDecorated) {
            val stubInfo: ModifierInfo = mock {
                on { modifier } doReturn
                    FakeGraphicsLayerModifier(mapOf("alpha" to 0.5f))
            }
            whenever(stubWrapper.layoutInfo.getModifierInfo()).thenReturn(listOf(stubInfo))
        }
        whenever(mockSemanticsUtils.getImagePrivacyOverride(root)).thenReturn(ImagePrivacy.MASK_ALL)
        stubImages.forEach { whenever(mockSemanticsUtils.isImage(it)).thenReturn(true) }
        val mockResolver: ComposeVisualChildrenResolver = mock()
        whenever(mockResolver.canIndex(root)).thenReturn(true)
        doAnswer { call ->
            call.getArgument<(SemanticsNode) -> Unit>(3).invoke(stubWrapper)
            listOf(stubWrapper)
        }.whenever(mockResolver).children(eq(root), any(), any(), any())
        whenever(mockResolver.children(eq(stubWrapper), any(), any(), any())).thenReturn(stubImages)
        val testedDecomposer = GranularComposeDecomposer(
            semanticsUtils = mockSemanticsUtils,
            reflectionUtils = mockReflectionUtils,
            isIncompatible = fakeIsIncompatible,
            visualChildrenResolver = mockResolver
        )

        // When
        val result = testedDecomposer.decompose(mockHost, request(imagePrivacy = ImagePrivacy.MASK_NONE))

        // Then - the real image boundary keeps inherited masking through the synthetic wrapper.
        val captured = checkNotNull(result)
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.PrivacyPlaceholder>())
            .hasSize(stubImages.size)
            .allMatch { it.label == "Image" }
        assertThat(captured.nodes).hasSize(fakeExpectedLayers)
        assertThat(
            captured.nodes.any { layer -> layer.modifiers.any { it is CapturedModifier.Opacity && it.value == 0.5 } }
        ).isEqualTo(fakeDecorated)
        verify(mockSemanticsUtils, never()).getImagePrivacyOverride(stubWrapper)
        verify(mockSemanticsUtils, never()).getTextAndInputPrivacyOverride(stubWrapper)
        verify(mockSemanticsUtils, never()).resolveTextLayoutInfo(eq(stubWrapper), any(), any(), anyOrNull())
        stubImages.forEach {
            verify(
                mockSemanticsUtils,
                never()
            ).resolveCompositionPainter(eq(it), any(), anyOrNull(), any(), anyOrNull(), any(), any())
        }
    }

    @Test
    fun `M hand off native interop with its effective privacy W decompose() { inherited and local overrides }`() {
        // Given
        val stubInterop = node()
        val root = scene(stubInterop)
        whenever(mockReflectionUtils.getInteropView(stubInterop)).thenReturn(mock())
        whenever(
            mockSemanticsUtils.getTextAndInputPrivacyOverride(root)
        ).thenReturn(TextAndInputPrivacy.MASK_ALL_INPUTS)
        whenever(mockSemanticsUtils.getImagePrivacyOverride(stubInterop)).thenReturn(ImagePrivacy.MASK_ALL)
        val fakeHandoffs = mutableListOf<Pair<ImagePrivacy, TextAndInputPrivacy>>()

        // When
        val result = testedDecomposer.decompose(
            mockHost,
            request(
                TextAndInputPrivacy.MASK_SENSITIVE_INPUTS,
                imagePrivacy = ImagePrivacy.MASK_NONE,
                nativeViewHandoff = { _, _, imagePrivacy, textPrivacy ->
                    fakeHandoffs += imagePrivacy to textPrivacy
                    true
                }
            )
        )

        // Then
        assertThat(result).isNotNull()
        assertThat(fakeHandoffs).containsExactly(ImagePrivacy.MASK_ALL to TextAndInputPrivacy.MASK_ALL_INPUTS)
    }

    @ParameterizedTest
    @CsvSource("false,MASK_ALL_INPUTS", "true,MASK_SENSITIVE_INPUTS")
    fun `M capture the progress track and value W decompose() { visible progress }`(
        fakeAdjustable: Boolean,
        fakePrivacy: TextAndInputPrivacy
    ) {
        // Given
        val stubProgress = progressNode(fakeAdjustable)

        // When
        val result = testedDecomposer.decompose(mockHost, request(fakePrivacy))

        // Then
        val shapes = checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Shape>()
        assertThat(shapes).hasSize(2)
        assertThat(shapes.last().bounds.x).isEqualTo(50L)
        verify(mockSemanticsUtils).getProgressBarRangeInfo(stubProgress)
    }

    @Test
    fun `M capture only the progress track W decompose() { adjustable value with masked inputs }`() {
        // Given
        progressNode(adjustable = true)

        // When
        val result = testedDecomposer.decompose(mockHost, request(TextAndInputPrivacy.MASK_ALL_INPUTS))

        // Then
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Shape>()).hasSize(1)
    }

    private fun progressNode(adjustable: Boolean): SemanticsNode {
        val stubProgress = node(bounds = GlobalBounds(0, 0, 100, 20))
        scene(stubProgress)
        whenever(
            mockSemanticsUtils.getProgressBarRangeInfo(stubProgress)
        ).thenReturn(ProgressBarRangeInfo(0.5f, 0f..1f))
        whenever(mockSemanticsUtils.isAdjustable(stubProgress)).thenReturn(adjustable)
        return stubProgress
    }

    private fun sourceBitmap(): Bitmap = mock {
        on { width } doReturn 20
        on { height } doReturn 20
    }

    private fun stubSourceImage(node: SemanticsNode, bitmap: Bitmap) {
        whenever(mockSemanticsUtils.isImage(node)).thenReturn(true)
        whenever(
            mockSemanticsUtils.resolveCompositionPainter(eq(node), any(), anyOrNull(), any(), anyOrNull(), any(), any())
        ).thenReturn(BitmapInfo(bitmap, false))
    }

    private fun textsOf(result: CompositionHostDecomposeResult?): List<String> =
        checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Text>().map { it.text }
}
