/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import android.graphics.Bitmap
import android.graphics.Rect
import android.view.View
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.InspectableValue
import androidx.compose.ui.platform.ValueElement
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.LayoutDirection
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CompositionIdentityFactory
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.compose.internal.mappers.semantics.TextLayoutInfo
import com.datadog.android.sessionreplay.compose.internal.utils.ReflectionUtils
import com.datadog.android.sessionreplay.compose.internal.utils.SemanticsUtils
import com.datadog.android.sessionreplay.internal.composition.CompositionHostDecomposeRequest
import com.datadog.android.sessionreplay.internal.composition.CompositionSourceImageResources
import com.datadog.android.sessionreplay.internal.composition.CompositionTextResources
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCaptureSink
import com.datadog.android.sessionreplay.utils.GlobalBounds
import fr.xgouchet.elmyr.Forge
import org.junit.jupiter.api.BeforeEach
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.concurrent.atomic.AtomicBoolean
import androidx.compose.ui.geometry.Rect as ComposeRect

internal abstract class GranularComposeTestFixture {
    protected val mockSemanticsUtils: SemanticsUtils = mock()
    protected val mockReflectionUtils: ReflectionUtils = mock()
    protected val mockLogger: InternalLogger = mock()
    protected val mockHost: View = mock<AbstractComposeView>()
    protected val stubIdentityFactory: CompositionIdentityFactory = mock()
    protected val fakeHostIdentity: CapturedIdentity = mock()
    protected val fakeIsIncompatible = AtomicBoolean(false)
    protected val testedDecomposer = GranularComposeDecomposer(
        semanticsUtils = mockSemanticsUtils,
        reflectionUtils = mockReflectionUtils,
        isIncompatible = fakeIsIncompatible
    )
    protected lateinit var forge: Forge

    @BeforeEach
    fun setUp(forge: Forge) {
        this.forge = forge
        // Mockito answers 0 for a boxed Long; nodes have no background unless a test stubs one.
        whenever(mockSemanticsUtils.resolveBackgroundColor(any<List<ModifierInfo>>())).thenReturn(null)
        whenever(mockSemanticsUtils.resolveBackgroundColor(any<SemanticsNode>())).thenReturn(null)
        whenever(stubIdentityFactory.composeNode(any(), any())).thenAnswer { mock<CapturedIdentity>() }
        whenever(stubIdentityFactory.shapeWireframe(any())).thenAnswer { mock<CapturedIdentity>() }
        whenever(stubIdentityFactory.textWireframe(any())).thenAnswer { mock<CapturedIdentity>() }
        whenever(stubIdentityFactory.placeholderWireframe(any())).thenAnswer { mock<CapturedIdentity>() }
        whenever(stubIdentityFactory.imageWireframe(any())).thenAnswer { mock<CapturedIdentity>() }
    }

    protected fun node(
        children: List<SemanticsNode> = emptyList(),
        bounds: GlobalBounds = GlobalBounds(10, 20, 30, 40),
        input: Boolean = false
    ): SemanticsNode {
        val config = SemanticsConfiguration()
        if (input) config[SemanticsProperties.EditableText] = AnnotatedString(forge.anAlphabeticalString())
        val stubLayout: LayoutInfo = mock {
            on { isAttached } doReturn true
            on { isPlaced } doReturn true
            on { layoutDirection } doReturn LayoutDirection.Ltr
            // A distinct list per node lets tests stub list-based lookups for one node only.
            on { getModifierInfo() } doReturn mutableListOf()
        }
        val fakeId = forge.anInt()
        val node: SemanticsNode = mock {
            on { id } doReturn fakeId
            on { this.children } doReturn children
            on { layoutInfo } doReturn stubLayout
            on { this.config } doReturn config
            on { boundsInRoot } doReturn ComposeRect(10f, 20f, 40f, 60f)
        }
        whenever(mockSemanticsUtils.resolveInnerBounds(eq(node), any())).thenReturn(bounds)
        // Image geometry follows the inner bounds unless a test describes padding or clipping.
        whenever(mockSemanticsUtils.resolveUnclippedBounds(eq(node), any())).thenAnswer {
            mockSemanticsUtils.resolveInnerBounds(node, it.getArgument(1))
        }
        whenever(mockSemanticsUtils.resolvePainterBounds(eq(node), any(), any())).thenAnswer {
            mockSemanticsUtils.resolveUnclippedBounds(node, it.getArgument(2))
        }
        whenever(mockSemanticsUtils.resolveVisibleBounds(eq(node), any())).thenAnswer {
            mockSemanticsUtils.resolveInnerBounds(node, it.getArgument(1))
        }
        return node
    }

    protected fun scene(vararg children: SemanticsNode): SemanticsNode {
        val root = node(children.toList())
        whenever(mockSemanticsUtils.findRootSemanticsNode(mockHost)).thenReturn(root)
        return root
    }

    protected fun request(
        privacy: TextAndInputPrivacy = TextAndInputPrivacy.MASK_ALL,
        shouldContinue: () -> Boolean = { true },
        pixelCapturePlaceholderLabelFor: (ImagePrivacy, CapturedBounds) -> String? = { _, _ -> null },
        pendingPixelCaptureSink: PendingPixelCaptureSink = PendingPixelCaptureSink.NoOp,
        imagePrivacy: ImagePrivacy = ImagePrivacy.MASK_NONE,
        nativeViewHandoff: (View, CapturedIdentity, ImagePrivacy, TextAndInputPrivacy) -> Boolean =
            { _, _, _, _ -> false },
        screenDensity: Float = 2f,
        unclassifiedPixelCaptureUnavailableLabel: String? = null,
        canDetectPixelCaptureSize: (widthPx: Int, heightPx: Int) -> Boolean = { _, _ -> true },
        sourceImageResources: CompositionSourceImageResources? = null,
        textResources: CompositionTextResources? = null
    ) =
        CompositionHostDecomposeRequest(
            identityFactory = stubIdentityFactory,
            hostIdentity = fakeHostIdentity,
            screenDensity = screenDensity,
            hostBounds = CapturedBounds(0, 0, 1000, 1000),
            imagePrivacy = imagePrivacy,
            textAndInputPrivacy = privacy,
            hasOptionSelectorParent = false,
            internalLogger = mockLogger,
            shouldContinue = shouldContinue,
            pixelCapturePlaceholderLabelFor = pixelCapturePlaceholderLabelFor,
            unclassifiedPixelCaptureUnavailableLabel = unclassifiedPixelCaptureUnavailableLabel,
            canDetectPixelCaptureSize = canDetectPixelCaptureSize,
            sourceImageResources = sourceImageResources,
            textResources = textResources,
            pendingPixelCaptureSink = pendingPixelCaptureSink,
            nativeViewHandoff = nativeViewHandoff
        )

    /** Unrecognized custom drawing, which still exercises the whole-host fallback. */
    protected fun drawingEffectNode(
        children: List<SemanticsNode> = listOf(node()),
        bounds: GlobalBounds = GlobalBounds(10, 20, 30, 40)
    ): SemanticsNode {
        // A node with its own drawing effect commonly has children too (e.g. a Card wrapping
        // content) - non-empty by default to prove capture doesn't depend on childlessness.
        val fakeNode = node(children = children, bounds = bounds)
        val fakeDrawModifier: Modifier = mock()
        whenever(mockReflectionUtils.isDrawModifierElement(fakeDrawModifier)).thenReturn(true)
        val stubModifierInfo: ModifierInfo = mock()
        whenever(stubModifierInfo.modifier).thenReturn(fakeDrawModifier)
        whenever(fakeNode.layoutInfo.getModifierInfo()).thenReturn(listOf(stubModifierInfo))
        return fakeNode
    }

    protected fun text(node: SemanticsNode, text: String): TextLayoutInfo {
        val layout = TextLayoutInfo(text, 0u, forge.aLong(min = 1L, max = 64L), null)
        whenever(mockSemanticsUtils.resolveTextLayoutInfo(eq(node), any(), any(), anyOrNull())).thenReturn(layout)
        return layout
    }
}

internal class FakeComposeHostCaptureRasterizer(
    private val bitmapsToReturn: (regions: List<Rect>) -> List<Bitmap?> = { regions ->
        regions.map { mock() }
    }
) : ComposeHostCaptureRasterizer {
    var callCount = 0
    var lastRegions: List<Rect> = emptyList()

    override fun captureRegions(
        hostView: View,
        regions: List<Rect>,
        internalLogger: InternalLogger
    ): List<Bitmap?> {
        callCount++
        lastRegions = regions
        return bitmapsToReturn(regions)
    }
}

/** Exposes [properties] through [InspectableValue], as the real `GraphicsLayerElement` (or [nameFallback]) does. */
internal class FakeGraphicsLayerModifier(
    private val properties: Map<String, Any?>,
    override val nameFallback: String = "graphicsLayer"
) : Modifier.Element, InspectableValue {
    override val valueOverride: Any? = null
    override val inspectableElements: Sequence<ValueElement>
        get() = properties.map { (name, value) -> ValueElement(name, value) }.asSequence()
}
