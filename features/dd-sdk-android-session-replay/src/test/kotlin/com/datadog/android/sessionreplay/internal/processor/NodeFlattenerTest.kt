/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.processor

import com.datadog.android.internal.heatmaps.HeatmapIdentifier
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.processor.WireframeUtils.ResolvedWireframe
import com.datadog.android.sessionreplay.internal.recorder.Node
import com.datadog.android.sessionreplay.model.MobileSegment
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.LinkedList
import kotlin.math.pow

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class NodeFlattenerTest {

    lateinit var testedNodeFlattener: NodeFlattener

    @Mock
    lateinit var mockWireframeUtils: WireframeUtils

    @BeforeEach
    fun `set up`() {
        val wireframeUtils = WireframeUtils()
        whenever(mockWireframeUtils.resolveWireframe(any())).thenAnswer { invocation ->
            wireframeUtils.resolveWireframe(invocation.getArgument(0))
        }
        whenever(mockWireframeUtils.checkWireframeIsValid(any())).thenReturn(true)
        whenever(mockWireframeUtils.checkWireframeIsCovered(any(), any())).thenReturn(false)
        testedNodeFlattener = NodeFlattener(mockWireframeUtils)
    }

    // region Unit Tests

    @Test
    fun `M flatten the tree using DFS W process { snapshot 2 levels }`(forge: Forge) {
        // Given
        val fakeSnapshot = forge.aSnapshot(2)

        // When
        val wireframes = testedNodeFlattener.flattenNode(fakeSnapshot)

        // Then
        val expectedList = fakeSnapshot.wireframes +
            fakeSnapshot.children[0].wireframes +
            fakeSnapshot.children[0].children[0].wireframes +
            fakeSnapshot.children[0].children[1].wireframes +
            fakeSnapshot.children[1].wireframes +
            fakeSnapshot.children[1].children[0].wireframes +
            fakeSnapshot.children[1].children[1].wireframes
        assertThat(wireframes).isEqualTo(expectedList)
    }

    @Test
    fun `M flatten the tree using DFS W process { snapshot n levels }`(forge: Forge) {
        // Given
        val maxWidth = 40L
        val maxHeight = 40L
        val expectedList: List<MobileSegment.Wireframe> =
            Array<MobileSegment.Wireframe>(forge.anInt(min = 10, max = 100)) {
                // just to avoid collisions we will add the wireframes manually
                val width = forge.aLong(min = 1, max = maxWidth)
                val height = forge.aLong(min = 1, max = maxHeight)
                val x = it * maxWidth
                val y = it * maxHeight
                forge.getForgery<MobileSegment.Wireframe.ShapeWireframe>()
                    .copy(width = width, height = height, x = x, y = y)
            }.toList()
        val fakeSnapshot = generateTreeFromList(expectedList)

        // When
        val wireframes = testedNodeFlattener.flattenNode(fakeSnapshot)

        // Then
        assertThat(wireframes).isEqualTo(expectedList)
    }

    @Test
    fun `M filter out the invalid wireframe W process`(forge: Forge) {
        // Given
        val expectedList: MutableList<MobileSegment.Wireframe> =
            Array<MobileSegment.Wireframe>(forge.anInt(min = 10, max = 20)) {
                forge.getForgery<MobileSegment.Wireframe.ShapeWireframe>()
            }.toMutableList()
        val fakeSnapshot = generateTreeFromList(expectedList)

        val randomIndex = forge.anInt(min = 0, max = expectedList.size)
        val excludedWireframe = expectedList.removeAt(randomIndex)
        whenever(mockWireframeUtils.checkWireframeIsValid(any())).thenAnswer { invocation ->
            invocation.getArgument<ResolvedWireframe>(0).wireframe != excludedWireframe
        }

        // When
        val wireframes = testedNodeFlattener.flattenNode(fakeSnapshot)

        // Then
        assertThat(wireframes).isEqualTo(expectedList)
    }

    @Test
    fun `M filter out the covered wireframe W process`(forge: Forge) {
        // Given
        val expectedList: MutableList<MobileSegment.Wireframe> =
            Array<MobileSegment.Wireframe>(forge.anInt(min = 10, max = 20)) {
                forge.getForgery<MobileSegment.Wireframe.ShapeWireframe>()
            }.toMutableList()
        val fakeSnapshot = generateTreeFromList(expectedList)

        val randomIndex = forge.anInt(min = 0, max = expectedList.size)
        val excludedWireframe = expectedList.removeAt(randomIndex)
        whenever(mockWireframeUtils.checkWireframeIsCovered(any(), any())).thenAnswer { invocation ->
            invocation.getArgument<ResolvedWireframe>(0).wireframe == excludedWireframe
        }

        // When
        val wireframes = testedNodeFlattener.flattenNode(fakeSnapshot)

        // Then
        assertThat(wireframes).isEqualTo(expectedList)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M keep hidden embedded wireframes and overlapping content W flattenNode()`(
        hiddenOnTop: Boolean,
        forge: Forge
    ) {
        // Given
        val fakeBottomWireframe = forge.anOpaqueWireframe()
        val fakeHiddenEmbeddedContent =
            forge.getForgery<MobileSegment.Wireframe.EmbeddedContentWireframe>().copy(
                x = fakeBottomWireframe.x,
                y = fakeBottomWireframe.y,
                width = fakeBottomWireframe.width,
                height = fakeBottomWireframe.height,
                clip = null,
                isVisible = false
            )
        val fakeWireframes = if (hiddenOnTop) {
            listOf(fakeBottomWireframe, fakeHiddenEmbeddedContent)
        } else {
            listOf(fakeHiddenEmbeddedContent, fakeBottomWireframe)
        }
        val fakeNode = Node(wireframes = fakeWireframes)
        testedNodeFlattener = NodeFlattener()

        // When
        val wireframes = testedNodeFlattener.flattenNode(fakeNode)

        // Then
        assertThat(wireframes).containsExactlyElementsOf(fakeWireframes)
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 1, 2, 1000])
    fun `M keep disjoint wireframes in order W flattenNode() { tail boundaries }`(
        wireframeCount: Int,
        forge: Forge
    ) {
        // Given
        val fakeWireframe = forge.anOpaqueWireframe()
        val fakeWireframes = List(wireframeCount) { index ->
            fakeWireframe.copy(
                id = fakeWireframe.id + index,
                x = fakeWireframe.x + index * fakeWireframe.width
            )
        }
        val fakeNode = Node(wireframes = fakeWireframes)
        testedNodeFlattener = NodeFlattener()

        // When
        val wireframes = testedNodeFlattener.flattenNode(fakeNode)

        // Then
        assertThat(wireframes).containsExactlyElementsOf(fakeWireframes)
    }

    @Test
    fun `M only remove wireframes covered by later wireframes W flattenNode()`(forge: Forge) {
        // Given
        val fakeCoveredWireframe = forge.anOpaqueWireframe()
        val fakeCoveringWireframe = fakeCoveredWireframe.copy(id = fakeCoveredWireframe.id + 1)
        val fakeUncoveredWireframe = fakeCoveredWireframe.copy(
            id = fakeCoveredWireframe.id + 2,
            x = fakeCoveredWireframe.x + fakeCoveredWireframe.width
        )
        val fakeBackground = fakeCoveredWireframe.copy(
            id = fakeCoveredWireframe.id + 3,
            width = fakeCoveredWireframe.width * 2
        )
        val fakeNode = Node(
            wireframes = listOf(fakeBackground),
            children = listOf(
                Node(wireframes = listOf(fakeCoveredWireframe, fakeCoveringWireframe)),
                Node(wireframes = listOf(fakeUncoveredWireframe))
            )
        )
        testedNodeFlattener = NodeFlattener()

        // When
        val wireframes = testedNodeFlattener.flattenNode(fakeNode)

        // Then
        assertThat(wireframes).containsExactly(fakeBackground, fakeCoveringWireframe, fakeUncoveredWireframe)
    }

    @Test
    fun `M keep tail views valid W flattenNode() { source list changes during coverage }`(forge: Forge) {
        // Given
        val fakeCoveredWireframe = forge.anOpaqueWireframe()
        val fakeCoveringWireframe = fakeCoveredWireframe.copy(id = fakeCoveredWireframe.id + 1)
        val fakeSourceWireframes = mutableListOf(fakeCoveredWireframe, fakeCoveringWireframe)
        val fakeNode = Node(wireframes = fakeSourceWireframes)
        val realWireframeUtils = WireframeUtils()
        whenever(mockWireframeUtils.checkWireframeIsCovered(any(), any())).thenAnswer { invocation ->
            fakeSourceWireframes.clear()
            realWireframeUtils.checkWireframeIsCovered(invocation.getArgument(0), invocation.getArgument(1))
        }

        // When
        val wireframes = testedNodeFlattener.flattenNode(fakeNode)

        // Then
        assertThat(fakeSourceWireframes).isEmpty()
        assertThat(wireframes).containsExactly(fakeCoveringWireframe)
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 10, 100])
    fun `M resolve bounds once per wireframe W flattenNode() { no parents }`(
        wireframeCount: Int,
        forge: Forge,
        @Mock mockBoundsUtils: BoundsUtils
    ) {
        // Given
        val fakeWireframe = forge.anOpaqueWireframe()
        val fakeWireframes = List(wireframeCount) { index ->
            fakeWireframe.copy(id = fakeWireframe.id + index, x = fakeWireframe.x + index * fakeWireframe.width)
        }
        whenever(mockBoundsUtils.resolveBounds(any())).thenAnswer { invocation ->
            BoundsUtils.resolveBounds(invocation.getArgument(0))
        }
        testedNodeFlattener = NodeFlattener(WireframeUtils(mockBoundsUtils))

        // When
        val wireframes = testedNodeFlattener.flattenNode(Node(wireframes = fakeWireframes))

        // Then
        assertThat(wireframes).containsExactlyElementsOf(fakeWireframes)
        argumentCaptor<MobileSegment.Wireframe>().apply {
            verify(mockBoundsUtils, times(wireframeCount)).resolveBounds(capture())
            assertThat(allValues).containsExactlyElementsOf(fakeWireframes)
        }
    }

    @Test
    fun `M resolve each parent bounds once W flattenNode() { siblings share parents }`(
        @IntForgery(min = 2, max = 10) fakeSiblingCount: Int,
        forge: Forge,
        @Mock mockBoundsUtils: BoundsUtils
    ) {
        // Given
        val fakeParents = List(forge.anInt(min = 1, max = 10)) { forge.anOpaqueWireframe() }
        val fakeSiblings = List(fakeSiblingCount) {
            Node(wireframes = listOf(forge.anOpaqueWireframe()), parents = fakeParents)
        }
        whenever(mockBoundsUtils.resolveBounds(any())).thenAnswer { invocation ->
            BoundsUtils.resolveBounds(invocation.getArgument(0))
        }
        testedNodeFlattener = NodeFlattener(WireframeUtils(mockBoundsUtils))

        // When
        testedNodeFlattener.flattenNode(Node(wireframes = emptyList(), children = fakeSiblings))

        // Then
        fakeParents.forEach { verify(mockBoundsUtils).resolveBounds(it) }
    }

    @Test
    fun `M not resolve parents bounds W flattenNode() { node without wireframes }`(forge: Forge) {
        // Given
        val fakeEmptyNodeParents = listOf(forge.anOpaqueWireframe())
        val fakeChildParents = listOf(forge.anOpaqueWireframe(), forge.anOpaqueWireframe())
        val fakeChild = Node(wireframes = listOf(forge.anOpaqueWireframe()), parents = fakeChildParents)
        val fakeEmptyNode = Node(wireframes = emptyList(), children = listOf(fakeChild), parents = fakeEmptyNodeParents)

        // When
        val wireframes = testedNodeFlattener.flattenNode(fakeEmptyNode)

        // Then
        assertThat(wireframes).hasSize(1)
        verify(mockWireframeUtils).resolveParentsBounds(fakeChildParents)
        verify(mockWireframeUtils, never()).resolveParentsBounds(fakeEmptyNodeParents)
    }

    @Test
    fun `M not check coverage W flattenNode() { invalid non-opaque wireframe }`(
        @Forgery fakeWireframe: MobileSegment.Wireframe.ImageWireframe
    ) {
        // Given
        whenever(mockWireframeUtils.checkWireframeIsValid(any())).thenReturn(false)

        // When
        val wireframes = testedNodeFlattener.flattenNode(Node(wireframes = listOf(fakeWireframe)))

        // Then
        assertThat(wireframes).isEmpty()
        verify(mockWireframeUtils, never()).checkWireframeIsCovered(any(), any())
    }

    @Test
    fun `M remove wireframes covered by an invalid opaque wireframe W flattenNode()`(forge: Forge) {
        // Given
        val fakeBottomWireframe = forge.anOpaqueWireframe()
        val fakeInvalidTopWireframe = fakeBottomWireframe.copy(id = fakeBottomWireframe.id + 1)
        val realWireframeUtils = WireframeUtils()
        whenever(mockWireframeUtils.checkWireframeIsValid(any())).thenAnswer { invocation ->
            invocation.getArgument<ResolvedWireframe>(0).wireframe != fakeInvalidTopWireframe
        }
        whenever(mockWireframeUtils.checkWireframeIsCovered(any(), any())).thenAnswer { invocation ->
            realWireframeUtils.checkWireframeIsCovered(invocation.getArgument(0), invocation.getArgument(1))
        }

        // When
        val wireframes = testedNodeFlattener.flattenNode(
            Node(wireframes = listOf(fakeBottomWireframe, fakeInvalidTopWireframe))
        )

        // Then
        assertThat(wireframes).isEmpty()
    }

    @Test
    fun `M remove all wireframes below a covering opaque wireframe W flattenNode() { stacked }`(forge: Forge) {
        // Given
        val fakeBottomWireframe = forge.anOpaqueWireframe()
        val fakeMiddleWireframe = fakeBottomWireframe.copy(
            id = fakeBottomWireframe.id + 1,
            width = fakeBottomWireframe.width + 1
        )
        val fakeTopWireframe = fakeMiddleWireframe.copy(
            id = fakeBottomWireframe.id + 2,
            height = fakeMiddleWireframe.height + 1
        )
        val fakeNode = Node(wireframes = listOf(fakeBottomWireframe, fakeMiddleWireframe, fakeTopWireframe))
        testedNodeFlattener = NodeFlattener()

        // When
        val wireframes = testedNodeFlattener.flattenNode(fakeNode)

        // Then
        assertThat(wireframes).containsExactly(fakeTopWireframe)
    }

    @Test
    fun `M keep wireframes above an outer opaque wireframe W flattenNode()`(forge: Forge) {
        // Given
        val fakeInnerWireframe = forge.anOpaqueWireframe()
        val fakeCoveredWireframe = fakeInnerWireframe.copy(id = fakeInnerWireframe.id + 1)
        val fakeOuterWireframe = fakeInnerWireframe.copy(
            id = fakeInnerWireframe.id + 2,
            width = fakeInnerWireframe.width * 2
        )
        val fakeTopInnerWireframe = fakeInnerWireframe.copy(id = fakeInnerWireframe.id + 3)
        val fakeNode = Node(wireframes = listOf(fakeCoveredWireframe, fakeOuterWireframe, fakeTopInnerWireframe))
        testedNodeFlattener = NodeFlattener()

        // When
        val wireframes = testedNodeFlattener.flattenNode(fakeNode)

        // Then
        assertThat(wireframes).containsExactly(fakeOuterWireframe, fakeTopInnerWireframe)
    }

    @RepeatedTest(16)
    fun `M remove wireframes covered by any later opaque wireframe W flattenNode() { overlapping wireframes }`(
        forge: Forge
    ) {
        // Given
        val fakeWireframes = forge.aList(size = forge.anInt(min = 1, max = 64)) {
            anOverlappingWireframe(id = anInt(min = 0, max = 1000).toLong())
        }
        testedNodeFlattener = NodeFlattener()

        // When
        val wireframes = testedNodeFlattener.flattenNode(Node(wireframes = fakeWireframes))

        // Then
        assertThat(wireframes).isEqualTo(pairwiseVisibleWireframes(fakeWireframes))
    }

    @Test
    fun `M resolve opacity once per wireframe W flattenNode() { transparent covering wireframes }`(
        @IntForgery(min = 3, max = 100) fakeWireframeCount: Int,
        forge: Forge,
        @Mock mockOpacity: Number
    ) {
        // Given
        whenever(mockOpacity.toFloat()).thenReturn(1f)
        val fakeWireframe = forge.anOpaqueWireframe()
        val fakeShapeStyle = forge.getForgery<MobileSegment.ShapeStyle>().copy(
            backgroundColor = forge.aStringMatching("#[0-9a-f]{6}00"),
            opacity = mockOpacity
        )
        val fakeWireframes = List(fakeWireframeCount) { index ->
            fakeWireframe.copy(id = fakeWireframe.id + index, shapeStyle = fakeShapeStyle)
        }
        testedNodeFlattener = NodeFlattener()

        // When
        val wireframes = testedNodeFlattener.flattenNode(Node(wireframes = fakeWireframes))

        // Then
        assertThat(wireframes).containsExactlyElementsOf(fakeWireframes)
        verify(mockOpacity, times(fakeWireframeCount)).toFloat()
    }

    @Test
    fun `M use clipped bounds for coverage W flattenNode()`(forge: Forge) {
        // Given
        val fakeBottomWireframe = forge.anOpaqueWireframe().copy(width = forge.aLong(min = 2, max = 1000))
        val fakeParentWireframe = fakeBottomWireframe.copy(
            id = fakeBottomWireframe.id + 1,
            width = fakeBottomWireframe.width / 2
        )
        val fakeCoveringWireframe = fakeParentWireframe.copy(id = fakeBottomWireframe.id + 2)
        val fakeNode = Node(
            wireframes = listOf(fakeParentWireframe),
            children = listOf(
                Node(wireframes = listOf(fakeBottomWireframe), parents = listOf(fakeParentWireframe)),
                Node(wireframes = listOf(fakeCoveringWireframe), parents = listOf(fakeParentWireframe))
            )
        )
        testedNodeFlattener = NodeFlattener()

        // When
        val wireframes = testedNodeFlattener.flattenNode(fakeNode)

        // Then
        assertThat(wireframes).containsExactly(fakeCoveringWireframe)
    }

    @Test
    fun `M retain invalid wireframes as coverage candidates W flattenNode()`(forge: Forge) {
        // Given
        val fakeBottomWireframe = forge.anOpaqueWireframe()
        val fakeClippedWireframe = fakeBottomWireframe.copy(
            clip = MobileSegment.WireframeClip(right = fakeBottomWireframe.width)
        )
        val fakeInvalidCoveringWireframe = fakeBottomWireframe.copy(id = fakeBottomWireframe.id + 1, width = 0)
        val fakeNode = Node(wireframes = listOf(fakeClippedWireframe, fakeInvalidCoveringWireframe))
        testedNodeFlattener = NodeFlattener()

        // When
        val wireframes = testedNodeFlattener.flattenNode(fakeNode)

        // Then
        assertThat(wireframes).isEmpty()
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M resolve coverage afresh W flattenNode() { reused wireframe ids }`(changeBounds: Boolean, forge: Forge) {
        // Given
        val fakeBottomWireframe = forge.anOpaqueWireframe()
        val fakeCoveringWireframe = fakeBottomWireframe.copy(id = fakeBottomWireframe.id + 1)
        val fakeUpdatedWireframe = if (changeBounds) {
            fakeCoveringWireframe.copy(x = fakeCoveringWireframe.x + fakeCoveringWireframe.width)
        } else {
            fakeCoveringWireframe.copy(shapeStyle = forge.getForgery<MobileSegment.ShapeStyle>().copy(opacity = 0f))
        }
        val fakeFirstNode = Node(wireframes = listOf(fakeBottomWireframe, fakeCoveringWireframe))
        val fakeSecondNode = Node(wireframes = listOf(fakeBottomWireframe, fakeUpdatedWireframe))
        testedNodeFlattener = NodeFlattener()

        // When
        val firstWireframes = testedNodeFlattener.flattenNode(fakeFirstNode)
        val secondWireframes = testedNodeFlattener.flattenNode(fakeSecondNode)

        // Then
        assertThat(firstWireframes).containsExactly(fakeCoveringWireframe)
        assertThat(secondWireframes).containsExactly(fakeBottomWireframe, fakeUpdatedWireframe)
    }

    @Test
    fun `M not have ConcurrentModificationException W flattenNode() { node wireframes modified during iteration }`(
        @IntForgery(min = 2, max = 100) fakeWireframeCount: Int,
        forge: Forge
    ) {
        // Given
        val fakeSourceWireframes = MutableList<MobileSegment.Wireframe>(fakeWireframeCount) {
            forge.getForgery<MobileSegment.Wireframe.ShapeWireframe>()
        }
        whenever(mockWireframeUtils.resolveWireframeClip(any(), anyOrNull())).thenAnswer {
            fakeSourceWireframes.removeAt(0)
            null
        }

        // When
        val wireframes = assertDoesNotThrow {
            testedNodeFlattener.flattenNode(generateFlattenNodeFromList(fakeSourceWireframes))
        }

        // Then
        assertThat(wireframes).hasSize(fakeWireframeCount)
    }

    // region permanentId / heatmap identifier copy

    @Test
    fun `M stamp permanentId on every wireframe W flattenNode() { heatmapIdentifier set }`(forge: Forge) {
        val fakeIdentifier = HeatmapIdentifier(forge.anAlphabeticalString())
        val fakeWireframes = MobileSegment.Wireframe::class.sealedSubclasses.map { subclass ->
            forge.getForgery(subclass.java)
                .copyWithPermanentId(null)
        }
        val fakeNode = Node(
            wireframes = fakeWireframes,
            children = emptyList(),
            parents = emptyList(),
            heatmapIdentifier = fakeIdentifier
        )

        val flattened = testedNodeFlattener.flattenNode(fakeNode)

        assertThat(flattened).hasSize(fakeWireframes.size)
        assertThat(flattened.map { it.permanentId() }).allMatch { it == fakeIdentifier.rawValue }
    }

    @Test
    fun `M leave permanentId untouched W flattenNode() { heatmapIdentifier null }`(forge: Forge) {
        // copyWithPermanentId(null) would overwrite — the null guard must be in place.
        val originalPermanentId = forge.anAlphabeticalString()
        val fakeShape = forge.getForgery<MobileSegment.Wireframe.ShapeWireframe>()
            .copy(permanentId = originalPermanentId)
        val fakeNode = Node(
            wireframes = listOf(fakeShape),
            children = emptyList(),
            parents = emptyList(),
            heatmapIdentifier = null
        )

        val flattened = testedNodeFlattener.flattenNode(fakeNode)

        assertThat(flattened).hasSize(1)
        assertThat(flattened[0].permanentId()).isEqualTo(originalPermanentId)
    }

    @Test
    fun `M stamp per-node permanentId W flattenNode() { multi-node tree with mixed identifiers }`(
        forge: Forge
    ) {
        val rootIdentifier = HeatmapIdentifier(forge.anAlphabeticalString())
        val childIdentifier = HeatmapIdentifier(forge.anAlphabeticalString())
        val rootWireframe = forge.getForgery<MobileSegment.Wireframe.ShapeWireframe>()
            .copy(permanentId = null)
        val taggedChildWireframe = forge.getForgery<MobileSegment.Wireframe.TextWireframe>()
            .copy(permanentId = null)
        val untaggedChildWireframe = forge.getForgery<MobileSegment.Wireframe.ImageWireframe>()
            .copy(permanentId = null)
        val root = Node(
            wireframes = listOf(rootWireframe),
            heatmapIdentifier = rootIdentifier,
            children = listOf(
                Node(
                    wireframes = listOf(taggedChildWireframe),
                    heatmapIdentifier = childIdentifier
                ),
                Node(
                    wireframes = listOf(untaggedChildWireframe),
                    heatmapIdentifier = null
                )
            )
        )

        val flattened = testedNodeFlattener.flattenNode(root)

        assertThat(flattened).hasSize(3)
        assertThat(flattened[0].permanentId()).isEqualTo(rootIdentifier.rawValue)
        assertThat(flattened[1].permanentId()).isEqualTo(childIdentifier.rawValue)
        assertThat(flattened[2].permanentId()).isNull()
    }

    // endregion

    // endregion

    // region Internals

    private fun Forge.anOpaqueWireframe(): MobileSegment.Wireframe.ShapeWireframe {
        return getForgery<MobileSegment.Wireframe.ShapeWireframe>().copy(
            x = aPositiveInt().toLong(),
            y = aPositiveInt().toLong(),
            width = aPositiveInt(strict = true).toLong(),
            height = aPositiveInt(strict = true).toLong(),
            clip = null,
            shapeStyle = getForgery<MobileSegment.ShapeStyle>().copy(
                backgroundColor = aStringMatching("#[0-9a-f]{6}ff"),
                opacity = 1f
            )
        )
    }

    private fun Forge.anOverlappingWireframe(id: Long): MobileSegment.Wireframe {
        val x = aLong(min = 0, max = 8)
        val y = aLong(min = 0, max = 8)
        val width = aLong(min = 0, max = 8)
        val height = aLong(min = 0, max = 8)
        val opaqueStyle = MobileSegment.ShapeStyle(backgroundColor = "#ffffffff", opacity = 1f)
        val translucentStyle = MobileSegment.ShapeStyle(backgroundColor = "#ffffff80", opacity = 1f)
        return when (anInt(min = 0, max = 4)) {
            0 -> MobileSegment.Wireframe.ShapeWireframe(id, x, y, width, height, shapeStyle = opaqueStyle)
            1 -> MobileSegment.Wireframe.ShapeWireframe(id, x, y, width, height, shapeStyle = translucentStyle)
            2 -> MobileSegment.Wireframe.ImageWireframe(id, x, y, width, height)
            else -> getForgery<MobileSegment.Wireframe.EmbeddedContentWireframe>().copy(
                id = id,
                x = x,
                y = y,
                width = width,
                height = height,
                clip = null,
                shapeStyle = null
            )
        }
    }

    private fun pairwiseVisibleWireframes(wireframes: List<MobileSegment.Wireframe>): List<MobileSegment.Wireframe> {
        val wireframeUtils = WireframeUtils()
        val resolvedWireframes = wireframes.map { wireframeUtils.resolveWireframe(it) }
        return resolvedWireframes.filterIndexed { index, resolved ->
            val wireframe = resolved.wireframe
            val isHiddenEmbedded =
                wireframe is MobileSegment.Wireframe.EmbeddedContentWireframe && wireframe.isVisible == false
            val isCovered = !isHiddenEmbedded &&
                resolvedWireframes.subList(index + 1, resolvedWireframes.size).any {
                    it.hasOpaqueBackground && BoundsUtils.isCovering(it.bounds, resolved.bounds)
                }
            wireframeUtils.checkWireframeIsValid(resolved) && !isCovered
        }.map { it.wireframe }
    }

    private fun generateFlattenNodeFromList(list: List<MobileSegment.Wireframe>): Node {
        return Node(
            wireframes = list,
            children = emptyList(),
            parents = emptyList()
        )
    }

    private fun generateTreeFromList(list: List<MobileSegment.Wireframe>): Node {
        val mutableList = list.toMutableList()
        val root = mutableList.removeAt(0).toNode()
        val middle = mutableList.size / 2
        // add left
        // we need to create a new list as Kotlin .subList reuses the old list
        addLeafsToParent(root, ArrayList(mutableList.subList(0, middle)))
        // add right
        addLeafsToParent(root, ArrayList(mutableList.subList(middle, mutableList.size)))
        return root
    }

    private fun addLeafsToParent(parent: Node, leafs: MutableList<MobileSegment.Wireframe>) {
        if (leafs.isEmpty()) {
            return
        }
        val leafToAdd = leafs.removeAt(0).toNode()
        parent.addChild(leafToAdd)
        val middle = leafs.size / 2
        // add left
        addLeafsToParent(leafToAdd, ArrayList(leafs.subList(0, middle)))
        // add right
        addLeafsToParent(leafToAdd, ArrayList(leafs.subList(middle, leafs.size)))
    }

    private fun Node.addChild(node: Node) {
        (this.children as LinkedList).add(node)
    }

    private fun MobileSegment.Wireframe.toNode(parent: Node? = null): Node {
        val parents = parent?.parents ?: emptyList()
        whenever(mockWireframeUtils.resolveWireframeClip(this, null))
            .thenReturn(this.clip())
        return Node(
            wireframes = listOf(this),
            children = LinkedList(),
            parents = parents
        )
    }

    private fun Forge.aSnapshot(treeLevel: Int, childrenSize: Int = 2): Node {
        val dimensionsMultiplierFactor = childrenSize.toFloat().pow(treeLevel).toLong()
        val root = Node(
            wireframes = aList {
                val baseWidth = aLong(min = 200, max = 300)
                val baseHeight = aLong(min = 300, max = 400)
                MobileSegment.Wireframe.ShapeWireframe(
                    0,
                    0,
                    0,
                    baseWidth * dimensionsMultiplierFactor,
                    baseHeight * dimensionsMultiplierFactor
                )
            }

        )
        return root.copy(children = snapshots(root, 1, treeLevel, childrenSize))
    }

    private fun Forge.snapshots(parent: Node, treeLevel: Int, maxTreeLevel: Int, childrenSize: Int): List<Node> {
        val startIdIndex = childrenSize * parent.wireframes.last().id()
        val parentMinWidth = parent.wireframes.map { it.bounds() }.minOf { it.width }
        val parentMinHeight = parent.wireframes.map { it.bounds() }.minOf { it.height }
        val parentMaxY = parent.wireframes.map { it.bounds() }.maxOf { it.y }
        val parentMaxX = parent.wireframes.map { it.bounds() }.maxOf { it.x }
        val maxWidth = parentMinWidth / childrenSize
        val maxHeight = parentMinHeight / childrenSize
        if (maxWidth == 0L || maxHeight == 0L) {
            return emptyList()
        }

        return if (treeLevel <= maxTreeLevel) {
            Array(childrenSize) {
                val nodeId = startIdIndex + (treeLevel * 10 + it).toLong()
                val minY = parentMaxY + maxHeight * it
                val minX = parentMaxX + maxWidth * it
                val wireframes = aList { forgeWireframe(nodeId, minX, minY, maxWidth, maxHeight) }
                var node = Node(wireframes = wireframes)
                node = node.copy(
                    children = snapshots(
                        node,
                        treeLevel + 1,
                        maxTreeLevel,
                        childrenSize
                    )
                )
                node
            }.toList()
        } else {
            emptyList()
        }
    }

    private fun Forge.forgeWireframe(id: Long, x: Long, y: Long, width: Long, height: Long): MobileSegment.Wireframe {
        return when (val fakeWireframe = getForgery<MobileSegment.Wireframe>()) {
            is MobileSegment.Wireframe.ShapeWireframe -> fakeWireframe.copy(
                id = id,
                x = x,
                y = y,
                width = width,
                height = height,
                clip = null
            )
            is MobileSegment.Wireframe.TextWireframe -> fakeWireframe.copy(
                id = id,
                x = x,
                y = y,
                width = width,
                height = height,
                clip = null
            )
            is MobileSegment.Wireframe.ImageWireframe -> fakeWireframe.copy(
                id = id,
                x = x,
                y = y,
                width = width,
                height = height,
                clip = null
            )
            is MobileSegment.Wireframe.PlaceholderWireframe -> fakeWireframe.copy(
                id = id,
                x = x,
                y = y,
                width = width,
                height = height,
                clip = null
            )
            is MobileSegment.Wireframe.WebviewWireframe -> fakeWireframe.copy(
                id = id,
                x = x,
                y = y,
                width = width,
                height = height,
                clip = null
            )
            is MobileSegment.Wireframe.EmbeddedContentWireframe -> fakeWireframe.copy(
                id = id,
                x = x,
                y = y,
                width = width,
                height = height,
                clip = null
            )
        }
    }

    private fun MobileSegment.Wireframe.bounds(): Bounds {
        return when (this) {
            is MobileSegment.Wireframe.ShapeWireframe ->
                Bounds(this.x, this.y, this.width, this.height)
            is MobileSegment.Wireframe.TextWireframe ->
                Bounds(this.x, this.y, this.width, this.height)
            is MobileSegment.Wireframe.ImageWireframe ->
                Bounds(this.x, this.y, this.width, this.height)
            is MobileSegment.Wireframe.PlaceholderWireframe ->
                Bounds(this.x, this.y, this.width, this.height)
            is MobileSegment.Wireframe.WebviewWireframe ->
                Bounds(this.x, this.y, this.width, this.height)
            is MobileSegment.Wireframe.EmbeddedContentWireframe ->
                Bounds(this.x, this.y, this.width, this.height)
        }
    }

    private fun MobileSegment.Wireframe.clip(): MobileSegment.WireframeClip? {
        return when (this) {
            is MobileSegment.Wireframe.ShapeWireframe ->
                clip
            is MobileSegment.Wireframe.TextWireframe ->
                clip
            is MobileSegment.Wireframe.ImageWireframe ->
                clip
            is MobileSegment.Wireframe.PlaceholderWireframe ->
                clip
            is MobileSegment.Wireframe.WebviewWireframe ->
                clip
            is MobileSegment.Wireframe.EmbeddedContentWireframe ->
                clip
        }
    }

    private data class Bounds(val x: Long, val y: Long, val width: Long, val height: Long)

    private fun MobileSegment.Wireframe.id(): Long {
        return when (this) {
            is MobileSegment.Wireframe.ShapeWireframe -> this.id
            is MobileSegment.Wireframe.TextWireframe -> this.id
            is MobileSegment.Wireframe.ImageWireframe -> this.id
            is MobileSegment.Wireframe.PlaceholderWireframe -> this.id
            is MobileSegment.Wireframe.WebviewWireframe -> this.id
            is MobileSegment.Wireframe.EmbeddedContentWireframe -> this.id
        }
    }

    // endregion
}
