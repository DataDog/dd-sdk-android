/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import android.view.View
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.semantics.SemanticsNode
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedChild
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CompositionIdentityFactory
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.compose.internal.utils.ReflectionUtils
import com.datadog.android.sessionreplay.compose.internal.utils.SemanticsUtils
import com.datadog.android.sessionreplay.compose.test.elmyr.SessionReplayComposeForgeConfigurator
import com.datadog.android.sessionreplay.internal.composition.CompositionHostDecomposeRequest
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCaptureSink
import com.datadog.android.sessionreplay.utils.GlobalBounds
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.atomic.AtomicBoolean
import androidx.compose.ui.geometry.Rect as ComposeRect

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(SessionReplayComposeForgeConfigurator::class)
internal class GranularComposeDecomposerTest {

    private val mockSemanticsUtils: SemanticsUtils = mock()
    private val mockReflectionUtils: ReflectionUtils = mock()
    private lateinit var fakeIsIncompatible: AtomicBoolean
    private lateinit var testedDecomposer: GranularComposeDecomposer
    private val mockView: View = mock<AbstractComposeView>()

    @BeforeEach
    fun `set up`() {
        fakeIsIncompatible = AtomicBoolean(false)
        testedDecomposer = GranularComposeDecomposer(
            semanticsUtils = mockSemanticsUtils,
            reflectionUtils = mockReflectionUtils,
            isIncompatible = fakeIsIncompatible
        )
    }

    @Test
    fun `M return false W canDecompose() { no root semantics node }`() {
        // Given
        whenever(mockSemanticsUtils.findRootSemanticsNode(mockView)).thenReturn(null)

        // When
        val result = testedDecomposer.canDecompose(mockView)

        // Then
        assertThat(result).isFalse()
    }

    @Test
    fun `M claim only the composition owner W canDecompose() { already incompatible }`() {
        // Given
        fakeIsIncompatible.set(true)
        val stubOwner: View = mock()
        whenever(mockReflectionUtils.isAndroidComposeViewByName(stubOwner)).thenReturn(true)

        // When
        val ownerResult = testedDecomposer.canDecompose(stubOwner)
        val composeViewResult = testedDecomposer.canDecompose(mockView)

        // Then
        assertThat(ownerResult).isTrue()
        assertThat(composeViewResult).isFalse()
        verifyNoInteractions(mockSemanticsUtils)
    }

    @Test
    fun `M claim the composition owner W canDecompose() { no root semantics node }`() {
        // Given
        val stubOwner: View = mock()
        whenever(mockReflectionUtils.isAndroidComposeViewByName(stubOwner)).thenReturn(true)

        // When
        val result = testedDecomposer.canDecompose(stubOwner)

        // Then
        assertThat(result).isTrue()
    }

    @Test
    fun `M return null W decompose() { already incompatible }`() {
        // Given
        fakeIsIncompatible.set(true)
        val request: CompositionHostDecomposeRequest = mock {
            on { shouldContinue } doReturn { true }
        }

        // When
        val result = testedDecomposer.decompose(mockView, request)

        // Then
        assertThat(result).isNull()
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M disable and propagate failure W canDecompose() or decompose() { incompatible runtime }`(
        fakeRecognitionFailure: Boolean,
        @StringForgery fakeErrorMessage: String
    ) {
        // Given
        val fakeError = NoSuchMethodError(fakeErrorMessage)
        whenever(mockSemanticsUtils.findRootSemanticsNode(mockView)).thenThrow(fakeError)
        val request: CompositionHostDecomposeRequest = mock {
            on { shouldContinue } doReturn { true }
        }

        // When
        val thrown = assertThrows<NoSuchMethodError> {
            if (fakeRecognitionFailure) {
                testedDecomposer.canDecompose(mockView)
            } else {
                testedDecomposer.decompose(mockView, request)
            }
        }

        // Then
        assertThat(thrown).isSameAs(fakeError)
        assertThat(fakeIsIncompatible.get()).isTrue()
        assertThat(testedDecomposer.canDecompose(mockView)).isFalse()
        assertThat(testedDecomposer.decompose(mockView, request)).isNull()
        verify(mockSemanticsUtils).findRootSemanticsNode(mockView)
    }

    @ParameterizedTest
    @CsvSource(
        "probe,exception", "probe,assertion", "probe,oom",
        "capture,exception", "capture,assertion", "capture,oom",
        "touch,exception", "touch,assertion", "touch,oom"
    )
    fun `M propagate failure without disabling W capture entry points { capture-specific or fatal failure }`(
        fakeEntryPoint: String,
        fakeKind: String,
        @StringForgery fakeErrorMessage: String
    ) {
        // Given
        val fakeError = when (fakeKind) {
            "oom" -> OutOfMemoryError(fakeErrorMessage)
            "assertion" -> AssertionError(fakeErrorMessage)
            else -> IllegalStateException(fakeErrorMessage)
        }
        whenever(mockSemanticsUtils.findRootSemanticsNode(mockView)).thenThrow(fakeError)
        val request: CompositionHostDecomposeRequest = mock {
            on { shouldContinue } doReturn { true }
        }

        // When
        val thrown = assertThrows<Throwable> {
            when (fakeEntryPoint) {
                "probe" -> testedDecomposer.canDecompose(mockView)
                "touch" -> testedDecomposer.readTouchOverrideAreas(mockView) { true }
                else -> testedDecomposer.decompose(mockView, request)
            }
        }

        // Then
        assertThat(thrown).isSameAs(fakeError)
        assertThat(fakeIsIncompatible.get()).isFalse()
    }

    @Test
    fun `M keep another instance available W canDecompose() { incompatible runtime in one instance }`(
        @StringForgery fakeErrorMessage: String
    ) {
        // Given
        val testedFirst = GranularComposeDecomposer(mockSemanticsUtils, mockReflectionUtils)
        val testedSecond = GranularComposeDecomposer(mockSemanticsUtils, mockReflectionUtils)
        whenever(mockSemanticsUtils.findRootSemanticsNode(mockView))
            .thenThrow(NoSuchMethodError(fakeErrorMessage))
            .thenReturn(mock())
        assertThrows<NoSuchMethodError> { testedFirst.canDecompose(mockView) }

        // When
        val firstResult = testedFirst.canDecompose(mockView)
        val secondResult = testedSecond.canDecompose(mockView)

        // Then
        assertThat(firstResult).isFalse()
        assertThat(secondResult).isTrue()
    }

    @Test
    fun `M skip composition lookup W canDecompose() + decompose() { native View }`() {
        // Given
        val stubNativeView: View = mock()
        val request: CompositionHostDecomposeRequest = mock {
            on { shouldContinue } doReturn { true }
        }

        // When
        val recognized = testedDecomposer.canDecompose(stubNativeView)
        val result = testedDecomposer.decompose(stubNativeView, request)

        // Then
        assertThat(recognized).isFalse()
        assertThat(result).isNull()
        verifyNoInteractions(mockSemanticsUtils)
    }

    @Test
    fun `M return null W decompose() { no root semantics node }`() {
        // Given
        whenever(mockSemanticsUtils.findRootSemanticsNode(mockView)).thenReturn(null)
        val request: CompositionHostDecomposeRequest = mock {
            on { shouldContinue } doReturn { true }
        }

        // When
        val result = testedDecomposer.decompose(mockView, request)

        // Then
        assertThat(result).isNull()
        assertThat(fakeIsIncompatible.get()).isFalse()
    }

    @Test
    fun `M capture a leaf entering the viewport W decompose() { clipped leaf is skipped initially }`() {
        // Given
        val stubLeaf = mockNode(GlobalBounds(10, 110, 20, 20))
        val fakeRequest = requestWithLargeGroup(stubLeaf)

        // When
        val outsideResult = testedDecomposer.decompose(mockView, fakeRequest)

        // Then
        assertThat(outsideResult).isNotNull()
        assertThat(outsideResult?.nodes).isEmpty()
        assertThat(outsideResult?.wireframes).isEmpty()
        assertThat(fakeIsIncompatible.get()).isFalse()
        verify(mockSemanticsUtils, never()).resolveTextLayoutInfo(eq(stubLeaf), any(), any(), anyOrNull())

        // When
        whenever(mockSemanticsUtils.resolveInnerBounds(eq(stubLeaf), any()))
            .thenReturn(GlobalBounds(10, 90, 20, 20))
        whenever(stubLeaf.boundsInRoot).thenReturn(ComposeRect(10f, 90f, 30f, 110f))
        val enteringResult = testedDecomposer.decompose(mockView, fakeRequest)

        // Then
        assertThat(enteringResult?.nodes).hasSize(1)
        assertThat(enteringResult?.nodes?.single()?.bounds?.y).isEqualTo(90L)
        verify(mockSemanticsUtils).resolveTextLayoutInfo(eq(stubLeaf), any(), any(), anyOrNull())
    }

    @Test
    fun `M retain overflowing children W decompose() { parent bounds are outside viewport }`() {
        // Given
        val stubChild = mockNode(GlobalBounds(10, 10, 20, 20))
        val stubParent = mockNode(GlobalBounds(-50, 10, 20, 20), listOf(stubChild))
        val fakeRequest = requestWithLargeGroup(stubParent)

        // When
        val result = testedDecomposer.decompose(mockView, fakeRequest)

        // Then
        assertThat(result?.nodes).hasSize(2)
        assertThat(fakeIsIncompatible.get()).isFalse()
        verify(mockSemanticsUtils).resolveTextLayoutInfo(eq(stubChild), any(), any(), anyOrNull())
    }

    @Test
    fun `M retain nodes W decompose() { copied host clip is unknown }`() {
        // Given
        val stubLeaf = mockNode(GlobalBounds(10, 110, 20, 20))
        val fakeRequest = requestWithLargeGroup(stubLeaf, hostBounds = null)

        // When
        val result = testedDecomposer.decompose(mockView, fakeRequest)

        // Then
        assertThat(result?.nodes).hasSize(32)
        verify(mockSemanticsUtils).resolveTextLayoutInfo(eq(stubLeaf), any(), any(), anyOrNull())
    }

    @Test
    fun `M return an empty composition W decompose() { all leaves are clipped }`() {
        // Given
        val stubLeaves = List(32) { mockNode(GlobalBounds(10, 110, 20, 20)) }
        val fakeRequest = requestWithRoots(stubLeaves)

        // When
        val result = testedDecomposer.decompose(mockView, fakeRequest)

        // Then
        assertThat(result).isNotNull()
        assertThat(result?.rootChildren).isEmpty()
        assertThat(result?.nodes).isEmpty()
        assertThat(result?.wireframes).isEmpty()
        assertThat(fakeIsIncompatible.get()).isFalse()
    }

    @Test
    fun `M retain small groups W decompose() { selective culling below threshold }`() {
        // Given
        val stubLeaves = List(31) { mockNode(GlobalBounds(10, 110, 20, 20)) }
        val stubParent = mockNode(GlobalBounds(0, 0, 100, 100), stubLeaves)
        val fakeRequest = requestWithRoot(stubParent)

        // When
        val result = testedDecomposer.decompose(mockView, fakeRequest)

        // Then
        assertThat(result?.nodes).hasSize(32)
        stubLeaves.forEach { verify(mockSemanticsUtils).resolveTextLayoutInfo(eq(it), any(), any(), anyOrNull()) }
    }

    @Test
    fun `M cull large groups W decompose() { selective culling reaches threshold }`() {
        // Given
        val stubOffscreenLeaves = List(31) { mockNode(GlobalBounds(10, 110, 20, 20)) }
        val stubVisibleLeaf = mockNode(GlobalBounds(10, 10, 20, 20))
        val stubParent = mockNode(GlobalBounds(0, 0, 100, 100), stubOffscreenLeaves + stubVisibleLeaf)
        val fakeRequest = requestWithRoot(stubParent)

        // When
        val result = testedDecomposer.decompose(mockView, fakeRequest)

        // Then
        assertThat(result?.nodes).hasSize(2)
        stubOffscreenLeaves.forEach {
            verify(mockSemanticsUtils, never()).resolveTextLayoutInfo(eq(it), any(), any(), anyOrNull())
        }
        verify(mockSemanticsUtils).resolveTextLayoutInfo(eq(stubVisibleLeaf), any(), any(), anyOrNull())
    }

    @Test
    fun `M retain intersecting leaves W decompose() { partial visibility and zero extent }`() {
        // Given
        val fakeBounds = listOf(
            GlobalBounds(-19, 10, 20, 20),
            GlobalBounds(99, 10, 20, 20),
            GlobalBounds(10, -19, 20, 20),
            GlobalBounds(10, 99, 20, 20),
            GlobalBounds(10, 110, 0, 20)
        )
        val stubLeaves = fakeBounds.map { mockNode(it) }
        val fakeRequest = requestWithRoots(stubLeaves + List(27) { mockNode(GlobalBounds(10, 110, 20, 20)) })

        // When
        val result = testedDecomposer.decompose(mockView, fakeRequest)

        // Then
        assertThat(result?.nodes).hasSize(5)
        stubLeaves.forEach { verify(mockSemanticsUtils).resolveTextLayoutInfo(eq(it), any(), any(), anyOrNull()) }
    }

    @Test
    fun `M retain hidden placeholders W decompose() { leaf is outside host clip }`() {
        // Given
        val stubLeaf = mockNode(GlobalBounds(10, 110, 20, 20))
        whenever(mockSemanticsUtils.isNodeHidden(stubLeaf)).thenReturn(true)
        val fakeRequest = requestWithLargeGroup(stubLeaf)

        // When
        val result = testedDecomposer.decompose(mockView, fakeRequest)

        // Then
        assertThat(result?.nodes).hasSize(1)
        assertThat(result?.wireframes).hasSize(1)
        verify(mockSemanticsUtils, never()).resolveTextLayoutInfo(eq(stubLeaf), any(), any(), anyOrNull())
        verify(mockReflectionUtils, never()).getInteropView(stubLeaf)
    }

    @Test
    fun `M retain native handoff W decompose() { interop leaf is outside host clip }`() {
        // Given
        val stubLeaf = mockNode(GlobalBounds(10, 110, 20, 20))
        val stubInteropView: View = mock()
        whenever(mockReflectionUtils.getInteropView(stubLeaf)).thenReturn(stubInteropView)
        var fakeInteropIdentity: CapturedIdentity? = null
        val fakeRequest = requestWithLargeGroup(stubLeaf, nativeHandoff = { view, identity, _, _ ->
            assertThat(view).isSameAs(stubInteropView)
            fakeInteropIdentity = identity
            true
        })

        // When
        val result = testedDecomposer.decompose(mockView, fakeRequest)

        // Then
        assertThat(result?.rootChildren).containsExactly(CapturedChild.Layer(checkNotNull(fakeInteropIdentity)))
        assertThat(result?.nodes).isEmpty()
        assertThat(result?.wireframes).isEmpty()
        verify(mockSemanticsUtils, never()).resolveTextLayoutInfo(eq(stubLeaf), any(), any(), anyOrNull())
    }

    private fun mockNode(bounds: GlobalBounds, children: List<SemanticsNode> = emptyList()): SemanticsNode {
        val stubNode: SemanticsNode = mock()
        val stubLayout: LayoutInfo = mock()
        whenever(stubNode.layoutInfo).thenReturn(stubLayout)
        whenever(stubLayout.getModifierInfo()).thenReturn(emptyList())
        whenever(stubLayout.isAttached).thenReturn(true)
        whenever(stubLayout.isPlaced).thenReturn(true)
        whenever(stubNode.children).thenReturn(children)
        whenever(stubNode.boundsInRoot).thenReturn(
            Rect(
                bounds.x.toFloat(),
                bounds.y.toFloat(),
                (bounds.x + bounds.width).toFloat(),
                (bounds.y + bounds.height).toFloat()
            )
        )
        whenever(mockSemanticsUtils.resolveInnerBounds(eq(stubNode), any())).thenReturn(bounds)
        whenever(mockSemanticsUtils.resolveBackgroundColor(any<List<ModifierInfo>>())).thenReturn(null)
        return stubNode
    }

    private fun requestWithRoot(
        node: SemanticsNode,
        hostBounds: CapturedBounds? = CapturedBounds(0, 0, 100, 100),
        nativeHandoff: (View, CapturedIdentity, ImagePrivacy, TextAndInputPrivacy) -> Boolean = { _, _, _, _ -> false }
    ): CompositionHostDecomposeRequest = requestWithRoots(listOf(node), hostBounds, nativeHandoff)

    private fun requestWithLargeGroup(
        node: SemanticsNode,
        hostBounds: CapturedBounds? = CapturedBounds(0, 0, 100, 100),
        nativeHandoff: (View, CapturedIdentity, ImagePrivacy, TextAndInputPrivacy) -> Boolean = { _, _, _, _ -> false }
    ): CompositionHostDecomposeRequest = requestWithRoots(
        listOf(node) + List(31) { mockNode(GlobalBounds(10, 110, 20, 20)) },
        hostBounds,
        nativeHandoff
    )

    private fun requestWithRoots(
        nodes: List<SemanticsNode>,
        hostBounds: CapturedBounds? = CapturedBounds(0, 0, 100, 100),
        nativeHandoff: (View, CapturedIdentity, ImagePrivacy, TextAndInputPrivacy) -> Boolean = { _, _, _, _ -> false }
    ): CompositionHostDecomposeRequest {
        val stubRoot = mockNode(GlobalBounds(0, 0, 100, 100), nodes)
        whenever(mockSemanticsUtils.findRootSemanticsNode(mockView)).thenReturn(stubRoot)
        val stubIdentityFactory: CompositionIdentityFactory = mock()
        whenever(stubIdentityFactory.composeNode(any(), any())).thenAnswer { mock<CapturedIdentity>() }
        whenever(stubIdentityFactory.placeholderWireframe(any())).thenAnswer { mock<CapturedIdentity>() }
        whenever(stubIdentityFactory.imageWireframe(any())).thenAnswer { mock<CapturedIdentity>() }
        return CompositionHostDecomposeRequest(
            identityFactory = stubIdentityFactory,
            hostIdentity = mock(),
            screenDensity = 1f,
            hostBounds = hostBounds,
            imagePrivacy = ImagePrivacy.MASK_NONE,
            textAndInputPrivacy = TextAndInputPrivacy.MASK_ALL,
            hasOptionSelectorParent = false,
            internalLogger = mock(),
            shouldContinue = { true },
            pixelCapturePlaceholderLabelFor = { _, _ -> null },
            unclassifiedPixelCaptureUnavailableLabel = null,
            sourceImageResources = null,
            textResources = null,
            pendingPixelCaptureSink = PendingPixelCaptureSink.NoOp,
            nativeViewHandoff = nativeHandoff
        )
    }
}
