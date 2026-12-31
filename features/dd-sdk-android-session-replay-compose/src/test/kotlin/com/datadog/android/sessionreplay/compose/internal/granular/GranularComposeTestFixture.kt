/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import android.view.View
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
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
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCaptureSink
import com.datadog.android.sessionreplay.utils.GlobalBounds
import fr.xgouchet.elmyr.Forge
import org.junit.jupiter.api.BeforeEach
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.concurrent.atomic.AtomicBoolean
import org.mockito.Mockito.mock as mockJavaClass

internal abstract class GranularComposeTestFixture {
    private val layoutClass = Class.forName("androidx.compose.ui.node.LayoutNode")
    private val layoutChildren = layoutClass.getDeclaredMethod("getChildren\$ui_release")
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
        whenever(stubIdentityFactory.composeNode(any(), any())).thenAnswer { mock<CapturedIdentity>() }
        whenever(stubIdentityFactory.shapeWireframe(any())).thenAnswer { mock<CapturedIdentity>() }
        whenever(stubIdentityFactory.textWireframe(any())).thenAnswer { mock<CapturedIdentity>() }
        whenever(stubIdentityFactory.placeholderWireframe(any())).thenAnswer { mock<CapturedIdentity>() }
        whenever(stubIdentityFactory.imageWireframe(any())).thenAnswer { mock<CapturedIdentity>() }
    }

    protected fun node(
        children: List<SemanticsNode> = emptyList(),
        bounds: GlobalBounds = GlobalBounds(10, 20, 30, 40),
        input: Boolean = false,
        clearingSemantics: Boolean = false,
        boundsInRoot: Rect = Rect(10f, 20f, 40f, 60f),
        density: Density = Density(2f)
    ): SemanticsNode {
        val config = SemanticsConfiguration()
        if (input) config[SemanticsProperties.EditableText] = AnnotatedString(forge.anAlphabeticalString())
        if (clearingSemantics) config.isClearingSemantics = true
        val stubCoordinates: LayoutCoordinates = mock()
        whenever(stubCoordinates.localBoundingBoxOf(any(), any())).thenReturn(boundsInRoot)
        val stubLayout = mockJavaClass(layoutClass) as LayoutInfo
        whenever(stubLayout.coordinates).thenReturn(stubCoordinates)
        whenever(stubLayout.isAttached).thenReturn(true)
        whenever(stubLayout.isPlaced).thenReturn(true)
        whenever(stubLayout.density).thenReturn(density)
        whenever(stubLayout.getModifierInfo()).thenReturn(emptyList())
        val fakeId = forge.anInt()
        val node: SemanticsNode = mock {
            on { id } doReturn fakeId
            on { this.children } doReturn children
            on { layoutInfo } doReturn stubLayout
            on { this.config } doReturn config
            on { this.boundsInRoot } doReturn boundsInRoot
        }
        whenever(mockSemanticsUtils.resolveInnerBounds(eq(node), any())).thenReturn(bounds)
        whenever(mockSemanticsUtils.resolveBackgroundColor(node)).thenReturn(null)
        stubLayoutChildren(node) { node.children.map { it.layoutInfo } }
        return node
    }

    protected fun stubLayoutChildren(node: SemanticsNode, children: () -> List<LayoutInfo>) {
        whenever(layoutChildren.invoke(node.layoutInfo)).thenAnswer { children() }
    }

    protected fun scene(vararg children: SemanticsNode): SemanticsNode {
        val root = node(children.toList())
        whenever(mockSemanticsUtils.findRootSemanticsNode(mockHost)).thenReturn(root)
        return root
    }

    protected fun request(
        privacy: TextAndInputPrivacy = TextAndInputPrivacy.MASK_ALL,
        shouldContinue: () -> Boolean = { true },
        imagePrivacy: ImagePrivacy = ImagePrivacy.MASK_NONE,
        pixelCapturePlaceholderLabelFor: (CapturedBounds, ImagePrivacy) -> String? = { _, _ -> null },
        pendingPixelCaptureSink: PendingPixelCaptureSink = PendingPixelCaptureSink.NoOp,
        hostBounds: CapturedBounds? = CapturedBounds(0, 0, 1000, 1000)
    ) =
        CompositionHostDecomposeRequest(
            identityFactory = stubIdentityFactory,
            hostIdentity = fakeHostIdentity,
            screenDensity = 2f,
            hostBounds = hostBounds,
            textAndInputPrivacy = privacy,
            imagePrivacy = imagePrivacy,
            internalLogger = mockLogger,
            shouldContinue = shouldContinue,
            pixelCapturePlaceholderLabelFor = pixelCapturePlaceholderLabelFor,
            pendingPixelCaptureSink = pendingPixelCaptureSink,
            nativeViewHandoff = { _, _, _, _ -> false }
        )

    protected fun text(node: SemanticsNode, text: String): TextLayoutInfo {
        val layout = TextLayoutInfo(text, 0u, forge.aLong(min = 1L, max = 64L), null)
        whenever(mockSemanticsUtils.resolveTextLayoutInfo(eq(node), any())).thenReturn(layout)
        return layout
    }
}
