/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.datadog.android.compose.internal.utils

import androidx.compose.foundation.ClickableElement
import androidx.compose.foundation.CombinedClickableElement
import androidx.compose.foundation.ScrollingLayoutElement
import androidx.compose.foundation.gestures.ScrollableElement
import androidx.compose.foundation.selection.SelectableElement
import androidx.compose.foundation.selection.ToggleableElement
import androidx.compose.foundation.selection.TriStateToggleableElement
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.node.LayoutNode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.IntSize
import com.datadog.android.Datadog
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.compose.DatadogSemanticsPropertyKey
import com.datadog.tools.unit.forge.BaseConfigurator
import com.datadog.tools.unit.getFieldValue
import com.datadog.tools.unit.getStaticValue
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.same
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.stream.Stream

// Keep explicit LayoutNode types on helper results: KGP 2.2.10 otherwise emits
// error.NonExistentClass casts for this suppressed internal Compose type.
@Extensions(
    ExtendWith(
        MockitoExtension::class,
        ForgeExtension::class
    )
)
@ForgeConfiguration(value = BaseConfigurator::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class LayoutNodeUtilsTest {

    private val testedLayoutNodeUtils = LayoutNodeUtils()

    @Mock
    lateinit var mockSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @BeforeEach
    fun `set up`() {
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        val registry: Any = Datadog::class.java.getStaticValue("registry")
        val instances: MutableMap<String, SdkCore> = registry.getFieldValue("instances")
        instances += DEFAULT_INSTANCE_NAME to mockSdkCore
    }

    @AfterEach
    fun `tear down`() {
        Datadog.stopInstance(DEFAULT_INSTANCE_NAME)
    }

    // region Legacy Compose (SemanticsModifier)

    @Test
    fun `M return correct target node W call resolveLayoutNode {legacy compose}`(
        forge: Forge
    ) {
        // Given
        val fakeTagName = forge.aString()
        val isClickable = forge.aBool()
        val isScrollable = forge.aBool()
        val mockNode: LayoutNode = mockLegacyLayoutNode(
            fakeTagName,
            isClickable,
            isScrollable
        )

        // When
        val result = testedLayoutNodeUtils.resolveLayoutNode(mockNode)

        // Then
        assertThat(result).isEqualTo(
            LayoutNodeUtils.TargetNode(
                tag = fakeTagName,
                isScrollable = isScrollable,
                isClickable = isClickable
            )
        )
    }

    // endregion

    // region Clickable Modifier Elements

    @ParameterizedTest
    @MethodSource("clickableModifierElements")
    fun `M return clickable target node W resolveLayoutNode {clickable modifier element}`(
        testCase: ModifierTestCase,
        @StringForgery fakeTagName: String
    ) {
        // Given
        val mockNode: LayoutNode = mockLayoutNodeWithModifiers(fakeTagName, testCase.modifier)

        // When
        val result = testedLayoutNodeUtils.resolveLayoutNode(mockNode)

        // Then
        checkNotNull(result)
        assertThat(result.tag).isEqualTo(fakeTagName)
        assertThat(result.isClickable).isTrue()
        assertThat(result.isScrollable).isFalse()
    }

    // endregion

    // region Scrollable Modifier Elements

    @ParameterizedTest
    @MethodSource("scrollableModifierElements")
    fun `M return scrollable target node W resolveLayoutNode {scrollable modifier element}`(
        testCase: ModifierTestCase,
        @StringForgery fakeTagName: String
    ) {
        // Given
        val mockNode: LayoutNode = mockLayoutNodeWithModifiers(fakeTagName, testCase.modifier)

        // When
        val result = testedLayoutNodeUtils.resolveLayoutNode(mockNode)

        // Then
        checkNotNull(result)
        assertThat(result.tag).isEqualTo(fakeTagName)
        assertThat(result.isClickable).isFalse()
        assertThat(result.isScrollable).isTrue()
    }

    // endregion

    // region Error Handling

    @Test
    fun `M log WARN to telemetry W resolveLayoutNode() {getModifierInfo throws}`() {
        // Given
        val exception = RuntimeException("test exception")
        val mockNode = mock<LayoutNode>()
        whenever(mockNode.getModifierInfo()).thenThrow(exception)

        // When
        val result = testedLayoutNodeUtils.resolveLayoutNode(mockNode)

        // Then
        assertThat(result).isNull()
        argumentCaptor<() -> String> {
            verify(mockInternalLogger).log(
                eq(InternalLogger.Level.WARN),
                eq(listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY)),
                capture(),
                same(exception),
                eq(true),
                eq(null)
            )
            assertThat(firstValue()).isEqualTo("LayoutNodeUtils execution failure in resolveLayoutNode.")
        }
    }

    // endregion

    // region Layout Bounds

    @Test
    fun `M return content bounds W getLayoutNodeBoundsInWindow() {no layout modifiers}`(
        @Mock stubNode: LayoutInfo,
        @Mock stubCoordinates: LayoutCoordinates,
        @Mock stubParentCoordinates: LayoutCoordinates
    ) {
        // Given
        val fakeBounds = Rect(10f, 20f, 90f, 80f)
        whenever(stubNode.coordinates) doReturn stubCoordinates
        whenever(stubCoordinates.parentLayoutCoordinates) doReturn stubParentCoordinates
        whenever(stubCoordinates.parentCoordinates) doReturn stubParentCoordinates
        stubBoundsInWindow(stubParentCoordinates, stubCoordinates, fakeBounds)

        // When
        val result = testedLayoutNodeUtils.getLayoutNodeBoundsInWindow(stubNode)

        // Then
        assertThat(result).isEqualTo(fakeBounds)
    }

    @Test
    fun `M include all layout modifiers W getLayoutNodeBoundsInWindow() {nested layout}`(
        @Mock stubNode: LayoutInfo,
        @Mock stubInnerCoordinates: LayoutCoordinates,
        @Mock stubMiddleCoordinates: LayoutCoordinates,
        @Mock stubOuterCoordinates: LayoutCoordinates,
        @Mock stubParentCoordinates: LayoutCoordinates
    ) {
        // Given
        val fakeOuterBounds = Rect(10f, 20f, 90f, 80f)
        whenever(stubNode.coordinates) doReturn stubInnerCoordinates
        whenever(stubInnerCoordinates.parentLayoutCoordinates) doReturn stubParentCoordinates
        whenever(stubInnerCoordinates.parentCoordinates) doReturn stubMiddleCoordinates
        whenever(stubMiddleCoordinates.parentCoordinates) doReturn stubOuterCoordinates
        whenever(stubOuterCoordinates.parentCoordinates) doReturn stubParentCoordinates
        whenever(stubOuterCoordinates.parentLayoutCoordinates) doReturn stubParentCoordinates
        stubBoundsInWindow(stubParentCoordinates, stubOuterCoordinates, fakeOuterBounds)

        // When
        val result = testedLayoutNodeUtils.getLayoutNodeBoundsInWindow(stubNode)

        // Then
        assertThat(result).isEqualTo(fakeOuterBounds)
    }

    @Test
    fun `M include root layout modifiers W getLayoutNodeBoundsInWindow()`(
        @Mock stubNode: LayoutInfo,
        @Mock stubInnerCoordinates: LayoutCoordinates,
        @Mock stubOuterCoordinates: LayoutCoordinates
    ) {
        // Given
        val fakeOuterBounds = Rect(0f, 0f, 90f, 80f)
        whenever(stubNode.coordinates) doReturn stubInnerCoordinates
        whenever(stubInnerCoordinates.parentCoordinates) doReturn stubOuterCoordinates
        stubBoundsInWindow(stubOuterCoordinates, stubOuterCoordinates, fakeOuterBounds)

        // When
        val result = testedLayoutNodeUtils.getLayoutNodeBoundsInWindow(stubNode)

        // Then
        assertThat(result).isEqualTo(fakeOuterBounds)
    }

    @Test
    fun `M return root bounds W getLayoutNodeBoundsInWindow() {no layout modifiers}`(
        @Mock stubNode: LayoutInfo,
        @Mock stubCoordinates: LayoutCoordinates
    ) {
        // Given
        val fakeBounds = Rect(0f, 0f, 90f, 80f)
        whenever(stubNode.coordinates) doReturn stubCoordinates
        stubBoundsInWindow(stubCoordinates, stubCoordinates, fakeBounds)

        // When
        val result = testedLayoutNodeUtils.getLayoutNodeBoundsInWindow(stubNode)

        // Then
        assertThat(result).isEqualTo(fakeBounds)
    }

    @Test
    fun `M return null W getLayoutNodeBoundsInWindow() {coordinates detached}`(
        @Mock stubNode: LayoutInfo,
        @Mock stubCoordinates: LayoutCoordinates
    ) {
        // Given
        whenever(stubNode.coordinates) doReturn stubCoordinates
        whenever(stubCoordinates.parentLayoutCoordinates).thenThrow(IllegalStateException())

        // When
        val result = testedLayoutNodeUtils.getLayoutNodeBoundsInWindow(stubNode)

        // Then
        assertThat(result).isNull()
    }

    // endregion

    // region Private

    private fun mockLayoutNodeWithModifiers(
        tagName: String,
        vararg modifiers: Modifier.Element
    ): LayoutNode {
        val mockLayoutCoordinates = mock<LayoutCoordinates>()
        val mockSemanticsConfiguration = mock<SemanticsConfiguration> {
            whenever(it.getOrNull(DatadogSemanticsPropertyKey)).thenReturn(tagName)
        }

        val mockSemanticsModifier = mock<SemanticsModifier> {
            whenever(it.semanticsConfiguration).thenReturn(mockSemanticsConfiguration)
        }

        val modifierInfoList = mutableListOf(
            ModifierInfo(mockSemanticsModifier, mockLayoutCoordinates)
        )
        modifiers.forEach { modifier ->
            modifierInfoList.add(ModifierInfo(modifier, mockLayoutCoordinates))
        }

        return mock<LayoutNode> {
            whenever(it.getModifierInfo()) doReturn modifierInfoList
        }
    }

    private fun stubBoundsInWindow(
        stubRootCoordinates: LayoutCoordinates,
        stubCoordinates: LayoutCoordinates,
        bounds: Rect
    ) {
        whenever(stubRootCoordinates.size) doReturn IntSize(100, 100)
        whenever(stubRootCoordinates.localBoundingBoxOf(stubCoordinates, clipBounds = true)) doReturn bounds
        listOf(
            Offset(bounds.left, bounds.top),
            Offset(bounds.right, bounds.top),
            Offset(bounds.right, bounds.bottom),
            Offset(bounds.left, bounds.bottom)
        ).forEach { offset ->
            whenever(stubRootCoordinates.localToWindow(offset)) doReturn offset
        }
    }

    private fun mockLegacyLayoutNode(
        tagName: String,
        isClickable: Boolean = false,
        isScrollable: Boolean = false
    ): LayoutNode {
        val mockLayoutCoordinates = mock<LayoutCoordinates>()
        val mockSemanticsConfiguration = mock<SemanticsConfiguration> {
            whenever(it.contains(SemanticsActions.OnClick)).thenReturn(isClickable)
            whenever(it.contains(SemanticsActions.ScrollBy)).thenReturn(isScrollable)
            whenever(it.getOrNull(DatadogSemanticsPropertyKey)).thenReturn(tagName)
        }

        val mockSemanticsModifier = mock<SemanticsModifier> {
            whenever(it.semanticsConfiguration).thenReturn(mockSemanticsConfiguration)
        }

        val node = mock<LayoutNode> {
            whenever(it.getModifierInfo()) doReturn listOf(
                ModifierInfo(mockSemanticsModifier, mockLayoutCoordinates)
            )
        }
        return node
    }

    // endregion

    data class ModifierTestCase(
        val name: String,
        val modifier: Modifier.Element
    ) {
        override fun toString(): String = name
    }

    companion object {

        /**
         * LayoutNodeUtils sends telemetry with default SDK core instance, so in the test we must
         * register the mocked SDK core with default name from [SdkCoreRegistry.DEFAULT_INSTANCE_NAME].
         */
        private const val DEFAULT_INSTANCE_NAME = "_dd.sdk_core.default"

        @JvmStatic
        fun clickableModifierElements(): Stream<ModifierTestCase> = Stream.of(
            ModifierTestCase("TriStateToggleableElement", TriStateToggleableElement()),
            ModifierTestCase("ToggleableElement", ToggleableElement()),
            ModifierTestCase("ClickableElement", ClickableElement()),
            ModifierTestCase("CombinedClickableElement", CombinedClickableElement()),
            ModifierTestCase("SelectableElement", SelectableElement())
        )

        @JvmStatic
        fun scrollableModifierElements(): Stream<ModifierTestCase> = Stream.of(
            ModifierTestCase("ScrollingLayoutElement", ScrollingLayoutElement()),
            ModifierTestCase("ScrollableElement", ScrollableElement())
        )
    }
}
