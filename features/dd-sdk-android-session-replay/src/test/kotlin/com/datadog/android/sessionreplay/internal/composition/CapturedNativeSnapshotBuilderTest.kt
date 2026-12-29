/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedChild
import com.datadog.android.internal.sessionreplay.composition.CapturedClip
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CapturedLayer
import com.datadog.android.internal.sessionreplay.composition.CapturedLayerKind
import com.datadog.android.internal.sessionreplay.composition.CapturedModifier
import com.datadog.android.internal.sessionreplay.composition.CapturedTextStyle
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedMappingContext
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedViewData
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedViewMapperResult
import fr.xgouchet.elmyr.annotation.FloatForgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.isA
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class CapturedNativeSnapshotBuilderTest {
    @Mock lateinit var mockNativeData: CapturedViewData

    private lateinit var fakeFactory: DefaultCapturedIdentityFactory
    private lateinit var fakeWindowIdentity: CapturedIdentity
    private lateinit var fakeHostIdentity: CapturedIdentity
    private lateinit var fakeNodeIdentity: CapturedIdentity
    private lateinit var fakeContentIdentity: CapturedIdentity
    private lateinit var fakeInteropIdentity: CapturedIdentity
    private lateinit var fakeGeneration: CaptureGenerationContext
    private var fakeDensity: Float = 1f
    private val fakeContentBounds = CapturedBounds(40, 60, 120, 20)
    private val testedBuilder = CapturedNativeSnapshotBuilder()

    @BeforeEach
    fun setUp(
        @StringForgery fakeScope: String,
        @StringForgery fakeWindowId: String,
        @StringForgery fakeHostId: String,
        @StringForgery(regex = "node-[a-z]{8}") fakeNodeId: String,
        @StringForgery(regex = "interop-[a-z]{8}") fakeInteropId: String,
        @FloatForgery(min = 0.75f, max = 4f) fakeDensityValue: Float,
        @LongForgery(min = 1L) fakeGenerationId: Long
    ) {
        fakeFactory = DefaultCapturedIdentityFactory(RumViewIdentityScope(fakeScope))
        fakeWindowIdentity = fakeFactory.window(fakeWindowId)
        fakeHostIdentity = fakeFactory.composeHost(fakeWindowIdentity, fakeHostId)
        fakeContentIdentity = fakeFactory.layer(fakeHostIdentity, "composition-content")
        fakeNodeIdentity = fakeFactory.composeNode(fakeHostIdentity, fakeNodeId)
        fakeInteropIdentity = fakeFactory.composeNode(fakeHostIdentity, fakeInteropId)
        fakeDensity = fakeDensityValue
        fakeGeneration = CaptureGenerationContext(fakeGenerationId, 0L, 100L, CaptureTimeProvider { 0L })
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M assemble clipped composition and native content W build() { copied inputs }`(
        fakeRestrictiveHostClip: Boolean
    ) {
        // Given
        val fakeNativeWireframe = CapturedWireframe.Shape(
            fakeFactory.shapeWireframe(fakeInteropIdentity),
            fakeContentBounds,
            clip = CapturedClip(bottom = 3)
        )
        whenever(mockNativeData.map(any()))
            .thenReturn(CapturedViewMapperResult.Wireframes(fakeNativeWireframe))
        val fakeInput = snapshotInput(fakeRestrictiveHostClip, hostAlpha = 0.5)

        // When
        val result = testedBuilder.build(fakeInput, fakeGeneration)

        // Then
        val snapshot = checkNotNull(result)
        val fakeComposeWireframeIdentity = fakeFactory.shapeWireframe(fakeNodeIdentity)
        assertThat(snapshot.wireframes.single { it.identity == fakeComposeWireframeIdentity }.clip).isEqualTo(
            if (fakeRestrictiveHostClip) {
                CapturedClip(top = 2, left = 30, right = 30)
            } else {
                CapturedClip(top = 2, left = 15, right = 10)
            }
        )
        assertThat(snapshot.wireframes.single { it.identity == fakeNativeWireframe.identity }.clip).isEqualTo(
            if (fakeRestrictiveHostClip) {
                CapturedClip(bottom = 3, left = 30, right = 30)
            } else {
                CapturedClip(bottom = 3, left = 10, right = 10)
            }
        )
        assertThat(snapshot.layers.single { it.identity == fakeHostIdentity }.modifiers)
            .containsExactly(CapturedModifier.Opacity(0.5))
        assertThat(snapshot.layers.single { it.identity == fakeContentIdentity }.modifiers).containsExactly(
            CapturedModifier.Clip(
                if (fakeRestrictiveHostClip) "M20 0 H80 V100 H20 Z" else "M0 0 H100 V100 H0 Z"
            )
        )
        assertThat(snapshot.layers.single { it.identity == fakeWindowIdentity }.modifiers).isEmpty()
        assertThat(snapshot.layers.single { it.identity == fakeInteropIdentity }.modifiers).isEmpty()
        assertThat(snapshot.layers.single { it.identity == fakeHostIdentity }.children)
            .containsExactly(CapturedChild.Layer(fakeContentIdentity))
        assertThat(snapshot.layers.single { it.identity == fakeContentIdentity }.children).containsExactly(
            CapturedChild.Layer(fakeNodeIdentity),
            CapturedChild.Layer(fakeInteropIdentity)
        )
        assertThat(snapshot.layers.single { it.identity == fakeInteropIdentity }.kind)
            .isEqualTo(CapturedLayerKind.NATIVE_VIEW)
        val mappingContextCaptor = argumentCaptor<CapturedMappingContext>()
        verify(mockNativeData).map(mappingContextCaptor.capture())
        assertThat(mappingContextCaptor.firstValue.ownerIdentity).isEqualTo(fakeInteropIdentity)
        assertThat(mappingContextCaptor.firstValue.screenDensity).isEqualTo(fakeDensity)
        assertThat(DefaultCapturedTreeValidator().validate(snapshot)).isEqualTo(CaptureValidationResult.Valid)
    }

    @ParameterizedTest
    @CsvSource(
        "200, 60, 10, 10, M150 10 H150 V20 H150 Z",
        "60, 200, 10, 10, M10 150 H20 V150 H10 Z",
        "60, 60, 0, 10, M10 10 H10 V20 H10 Z",
        "60, 60, 10, 0, M10 10 H20 V10 H10 Z"
    )
    fun `M preserve empty composition clips W build() { host intersection has no area }`(
        fakeClipX: Long,
        fakeClipY: Long,
        fakeClipWidth: Long,
        fakeClipHeight: Long,
        fakeExpectedPath: String
    ) {
        // Given
        whenever(mockNativeData.map(any())).thenReturn(CapturedViewMapperResult.None)
        val fakeInput = snapshotInput(
            explicitHostClip = CapturedBounds(fakeClipX, fakeClipY, fakeClipWidth, fakeClipHeight)
        )

        // When
        val result = testedBuilder.build(fakeInput, fakeGeneration)

        // Then
        val snapshot = checkNotNull(result)
        assertThat(snapshot.layers.single { it.identity == fakeContentIdentity }.modifiers)
            .containsExactly(CapturedModifier.Clip(fakeExpectedPath))
        assertThat(DefaultCapturedTreeValidator().validate(snapshot)).isEqualTo(CaptureValidationResult.Valid)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M discard the snapshot W build() { cancellation before or during native construction }`(
        fakeCancelledBeforeBuild: Boolean
    ) {
        // Given
        whenever(mockNativeData.map(any())).thenAnswer {
            fakeGeneration.expire()
            CapturedViewMapperResult.None
        }
        val fakeInput = snapshotInput()
        if (fakeCancelledBeforeBuild) fakeGeneration.expire()

        // When
        val result = testedBuilder.build(fakeInput, fakeGeneration)

        // Then
        assertThat(result).isNull()
        if (fakeCancelledBeforeBuild) {
            verifyNoInteractions(mockNativeData)
        } else {
            verify(mockNativeData).map(isA())
        }
    }

    @ParameterizedTest
    @CsvSource("0, true", "3, true", "64, true", "65, false", "10000, false")
    fun `M bound native handoff nesting W build() { deeply alternating composition and native content }`(
        fakeDepth: Int,
        fakeAccepted: Boolean
    ) {
        // Given
        whenever(mockNativeData.map(any())).thenReturn(CapturedViewMapperResult.None)
        val fakeInput = nestedSnapshotInput(fakeDepth)

        // When
        val result = assertDoesNotThrow<CapturedFullSnapshot?> { testedBuilder.build(fakeInput, fakeGeneration) }

        // Then
        if (fakeAccepted) {
            val snapshot = checkNotNull(result)
            assertThat(snapshot.layers).hasSize(3 * fakeDepth + 1)
            assertThat(DefaultCapturedTreeValidator().validate(snapshot)).isEqualTo(CaptureValidationResult.Valid)
            verify(mockNativeData).map(isA())
        } else {
            assertThat(result).isNull()
            verifyNoInteractions(mockNativeData)
        }
    }

    @Test
    fun `M retain supplied root and copied content W build() { repeated input }`(
        @Mock mockSnapshotFactory: CapturedIdentityFactory,
        @Mock mockOcclusionDetector: CapturedNativeViewOcclusionDetector,
        @LongForgery fakeTimestamp: Long
    ) {
        // Given
        val fakeRoot = fakeFactory.screenRoot()
        val fakeText = CapturedWireframe.Text(
            identity = fakeFactory.textWireframe(fakeWindowIdentity),
            bounds = fakeContentBounds,
            text = "unchanged text",
            textStyle = CapturedTextStyle("sans-serif", 12L, "#000000FF")
        )
        val fakeView = CapturedNativeView(
            identity = fakeWindowIdentity,
            parentIndex = -1,
            bounds = fakeContentBounds,
            alpha = 1.0,
            viewData = mockNativeData,
            clipToBounds = false,
            explicitClip = null,
            childPaddingClip = null
        )
        val fakeWindow = CapturedNativeWindow(fakeDensity, listOf(fakeView))
        val fakeInput = CapturedNativeSnapshot(
            timestamp = fakeTimestamp,
            scope = fakeFactory.scope,
            windows = listOf(fakeWindow),
            viewportSize = CapturedViewportSize(fakeContentBounds.width, fakeContentBounds.height),
            identityFactory = mockSnapshotFactory
        )
        whenever(mockSnapshotFactory.screenRoot()).thenReturn(fakeRoot)
        whenever(mockNativeData.map(any())).thenReturn(CapturedViewMapperResult.Wireframes(fakeText))
        whenever(mockOcclusionDetector.occludedViews(fakeWindow, fakeGeneration)).thenReturn(booleanArrayOf(false))
        val testedBuilder = CapturedNativeSnapshotBuilder(mockOcclusionDetector)

        // When
        val firstResult = testedBuilder.build(fakeInput, fakeGeneration)
        val secondResult = testedBuilder.build(fakeInput, fakeGeneration)

        // Then
        val first = checkNotNull(firstResult)
        val second = checkNotNull(secondResult)
        verify(mockSnapshotFactory, times(2)).screenRoot()
        assertThat(first.root?.identity).isEqualTo(fakeRoot)
        assertThat(first.layers.single().identity).isEqualTo(fakeWindowIdentity)
        assertThat(first.layers.single().children).containsExactly(CapturedChild.Wireframe(fakeText.identity))
        assertThat(first.wireframes).containsExactly(fakeText)
        assertThat(second).isEqualTo(first)
        val fakeMappingContexts = argumentCaptor<CapturedMappingContext>()
        verify(mockNativeData, times(2)).map(fakeMappingContexts.capture())
        fakeMappingContexts.allValues.forEach {
            assertThat(it.ownerIdentity).isEqualTo(fakeWindowIdentity)
            assertThat(it.identityFactory.scope).isEqualTo(fakeFactory.scope)
            assertThat(it.screenDensity).isEqualTo(fakeDensity)
        }
    }

    @Test
    fun `M assemble windows under one synthetic root in order W build()`(
        @Mock mockOcclusionDetector: CapturedNativeViewOcclusionDetector,
        @Mock mockIdentityFactory: CapturedIdentityFactory
    ) {
        // Given
        val fakeRootIdentity = fakeFactory.screenRoot()
        whenever(mockIdentityFactory.screenRoot()).thenReturn(fakeRootIdentity)
        val fakeFirstIdentity = fakeWindowIdentity
        val fakeSecondIdentity = fakeFactory.window(fakeWindowIdentity.localId + "-second")
        val fakeFirstWindow = copiedWindow(fakeFirstIdentity)
        val fakeSecondWindow = copiedWindow(fakeSecondIdentity)
        val fakeInput = CapturedNativeSnapshot(
            fakeGeneration.id,
            fakeFactory.scope,
            listOf(fakeFirstWindow, fakeSecondWindow),
            CapturedViewportSize(300L, 300L),
            identityFactory = mockIdentityFactory
        )
        whenever(mockNativeData.map(any())).thenReturn(CapturedViewMapperResult.None)
        whenever(mockOcclusionDetector.occludedViews(fakeFirstWindow, fakeGeneration)).thenReturn(booleanArrayOf(false))
        whenever(
            mockOcclusionDetector.occludedViews(fakeSecondWindow, fakeGeneration)
        ).thenReturn(booleanArrayOf(false))
        val testedBuilder = CapturedNativeSnapshotBuilder(mockOcclusionDetector)

        // When
        val result = testedBuilder.build(fakeInput, fakeGeneration)

        // Then
        val snapshot = checkNotNull(result)
        val root = checkNotNull(snapshot.root)
        assertThat(root.kind).isEqualTo(CapturedLayerKind.SYNTHETIC_SCREEN_ROOT)
        assertThat(root.children).containsExactly(
            CapturedChild.Layer(fakeFirstIdentity),
            CapturedChild.Layer(fakeSecondIdentity)
        )
        assertThat(snapshot.layers.map { it.identity }).containsExactly(fakeFirstIdentity, fakeSecondIdentity)
        assertThat(snapshot.layers.map { it.kind }).containsOnly(CapturedLayerKind.WINDOW_ROOT)
        assertThat(snapshot).isEqualTo(
            windowAssemblyContract(fakeRootIdentity, listOf(fakeFirstIdentity, fakeSecondIdentity), fakeGeneration.id)
        )
    }

    @Test
    fun `M produce the expected mixed tree W build()`(
        @Mock mockOcclusionDetector: CapturedNativeViewOcclusionDetector,
        @Mock mockRootData: CapturedViewData,
        @Mock mockIdentityFactory: CapturedIdentityFactory,
        @StringForgery fakeText: String
    ) {
        // Given
        val fakeRootIdentity = fakeFactory.screenRoot()
        whenever(mockIdentityFactory.screenRoot()).thenReturn(fakeRootIdentity)
        val fakeTextIdentity = fakeFactory.view(fakeWindowIdentity, "text")
        val fakeTextWireframe = CapturedWireframe.Text(
            fakeFactory.textWireframe(fakeTextIdentity),
            fakeContentBounds,
            text = fakeText,
            textStyle = CapturedTextStyle("sans-serif", 12L, "#000000FF")
        )
        val fakeRoot = copiedWindow(fakeWindowIdentity).views.single().copy(viewData = mockRootData)
        val fakeChild = fakeRoot.copy(
            identity = fakeTextIdentity,
            parentIndex = 0,
            bounds = fakeContentBounds,
            viewData = mockNativeData,
            kind = CapturedLayerKind.NATIVE_VIEW
        )
        val fakeWindow = CapturedNativeWindow(fakeDensity, listOf(fakeRoot, fakeChild))
        val fakeInput = CapturedNativeSnapshot(
            fakeGeneration.id,
            fakeFactory.scope,
            listOf(fakeWindow),
            CapturedViewportSize(300L, 300L),
            identityFactory = mockIdentityFactory
        )
        whenever(mockRootData.map(any())).thenReturn(CapturedViewMapperResult.None)
        whenever(mockNativeData.map(any())).thenReturn(CapturedViewMapperResult.Wireframes(fakeTextWireframe))
        whenever(mockOcclusionDetector.occludedViews(fakeWindow, fakeGeneration))
            .thenReturn(booleanArrayOf(false, false))
        val testedBuilder = CapturedNativeSnapshotBuilder(mockOcclusionDetector)

        // When
        val result = testedBuilder.build(fakeInput, fakeGeneration)

        // Then
        val snapshot = checkNotNull(result)
        assertThat(snapshot.wireframes).containsExactly(fakeTextWireframe)
        assertThat(snapshot.layers.single { it.identity == fakeWindowIdentity }.children)
            .containsExactly(CapturedChild.Layer(fakeTextIdentity))
        assertThat(snapshot.layers.single { it.identity == fakeTextIdentity }.children)
            .containsExactly(CapturedChild.Wireframe(fakeTextWireframe.identity))
        assertThat(snapshot).isEqualTo(
            mixedTreeContract(
                fakeRootIdentity,
                fakeWindowIdentity,
                fakeTextIdentity,
                fakeTextWireframe,
                fakeGeneration.id
            )
        )
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M paint dimming below dialog over the screen W build()`(
        fakeHasDimBounds: Boolean,
        @Mock mockOcclusionDetector: CapturedNativeViewOcclusionDetector
    ) {
        // Given
        val fakeMainRoot = copiedWindow(fakeWindowIdentity).views.single()
        val fakeMain = copiedWindow(fakeWindowIdentity).copy(
            views = listOf(
                fakeMainRoot.copy(
                    bounds = if (fakeHasDimBounds) CapturedBounds(100, 100, 100, 100) else fakeMainRoot.bounds
                )
            )
        )
        val fakeDialogIdentity = fakeFactory.window(fakeWindowIdentity.localId + "-dialog")
        val fakeDialogRoot = copiedWindow(fakeDialogIdentity).views.single().copy(
            bounds = CapturedBounds(40L, 31L, 280L, 801L)
        )
        val fakeDialog = fakeMain.copy(views = listOf(fakeDialogRoot), dimAmount = 0.6)
        val fakeInput = CapturedNativeSnapshot(
            fakeGeneration.id,
            fakeFactory.scope,
            listOf(fakeMain, fakeDialog),
            CapturedViewportSize(300L, 300L),
            dimBounds = CapturedBounds(0, 0, 300, 300).takeIf { fakeHasDimBounds }
        )
        whenever(mockNativeData.map(any())).thenReturn(CapturedViewMapperResult.None)
        whenever(mockOcclusionDetector.occludedViews(fakeMain, fakeGeneration)).thenReturn(booleanArrayOf(false))
        whenever(mockOcclusionDetector.occludedViews(fakeDialog, fakeGeneration)).thenReturn(booleanArrayOf(false))
        val testedBuilder = CapturedNativeSnapshotBuilder(mockOcclusionDetector)

        // When
        val result = testedBuilder.build(fakeInput, fakeGeneration)

        // Then
        val snapshot = checkNotNull(result)
        val dim = snapshot.wireframes.filterIsInstance<CapturedWireframe.Shape>()
            .single { it.style?.backgroundColor == "#00000099" }
        assertThat(dim.bounds).isEqualTo(CapturedBounds(0, 0, 300, 300))
        val wrapper = snapshot.layers.single { it.children.firstOrNull() == CapturedChild.Wireframe(dim.identity) }
        assertThat(wrapper.bounds).isEqualTo(dim.bounds)
        assertThat(wrapper.children).containsExactly(
            CapturedChild.Wireframe(dim.identity),
            CapturedChild.Layer(fakeDialogRoot.identity)
        )
        assertThat(checkNotNull(snapshot.root).children).containsExactly(
            CapturedChild.Layer(fakeWindowIdentity),
            CapturedChild.Layer(wrapper.identity)
        )
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M skip construction W build() { dim preparation fails or generation expired }`(
        fakeExpired: Boolean,
        @Mock mockPrepare: (CapturedNativeSnapshot, CaptureGenerationContext) -> CapturedNativeSnapshot?,
        @Mock mockOcclusionDetector: CapturedNativeViewOcclusionDetector
    ) {
        // Given
        val testedBuilder = CapturedNativeSnapshotBuilder(mockOcclusionDetector)
        val fakeInput = snapshotInput().copy(prepareDimming = mockPrepare)
        if (fakeExpired) fakeGeneration.expire()

        // When
        val result = testedBuilder.build(fakeInput, fakeGeneration)

        // Then
        assertThat(result).isNull()
        if (fakeExpired) verifyNoInteractions(mockPrepare) else verify(mockPrepare).invoke(fakeInput, fakeGeneration)
    }

    @Test
    fun `M use prepared order and preserve screen bounds W build() { Task windows reordered }`(
        @Mock mockPrepare: (CapturedNativeSnapshot, CaptureGenerationContext) -> CapturedNativeSnapshot?,
        @Mock mockOcclusionDetector: CapturedNativeViewOcclusionDetector
    ) {
        // Given
        val testedBuilder = CapturedNativeSnapshotBuilder(mockOcclusionDetector)
        whenever(mockOcclusionDetector.occludedViews(any(), any())).thenReturn(BooleanArray(0))
        val fakeFirst = snapshotInput().windows.first()
        val fakeSecondRoot = fakeFirst.views.first().copy(
            identity = fakeFactory.window("second"),
            bounds = CapturedBounds(10, 20, 100, 120)
        )
        val fakeSecond = fakeFirst.copy(views = listOf(fakeSecondRoot))
        val fakeInput = snapshotInput().copy(windows = listOf(fakeFirst, fakeSecond), prepareDimming = mockPrepare)
        whenever(mockPrepare.invoke(fakeInput, fakeGeneration))
            .thenReturn(fakeInput.copy(windows = listOf(fakeSecond, fakeFirst), prepareDimming = null))

        // When
        val result = testedBuilder.build(fakeInput, fakeGeneration)

        // Then
        val snapshot = checkNotNull(result)
        val root = checkNotNull(snapshot.root)
        assertThat(root.bounds).isEqualTo(fakeFirst.views.first().bounds)
        assertThat(root.children.map { it.identity })
            .containsExactly(fakeSecondRoot.identity, fakeFirst.views.first().identity)
    }

    @Test
    fun `M preserve independent dim rectangles W build() { two panes }`(
        @Mock mockOcclusionDetector: CapturedNativeViewOcclusionDetector
    ) {
        // Given
        val testedBuilder = CapturedNativeSnapshotBuilder(mockOcclusionDetector)
        whenever(mockOcclusionDetector.occludedViews(any(), any())).thenReturn(BooleanArray(0))
        val fakeLeft = CapturedBounds(0, 0, 300, 300)
        val fakeRight = CapturedBounds(300, 0, 300, 300)
        val fakeRoot = snapshotInput().windows.first().views.first().copy(bounds = fakeLeft)
        val fakeFirst = CapturedNativeWindow(fakeDensity, listOf(fakeRoot), dimAmount = 0.6, dimBounds = fakeLeft)
        val fakeSecond = fakeFirst.copy(
            views = listOf(fakeRoot.copy(identity = fakeFactory.window("right"), bounds = fakeRight)),
            dimAmount = 0.3,
            dimBounds = fakeRight
        )
        val fakeInput = snapshotInput().copy(windows = listOf(fakeFirst, fakeSecond), dimBounds = null)

        // When
        val result = testedBuilder.build(fakeInput, fakeGeneration)

        // Then
        val snapshot = checkNotNull(result)
        assertThat(snapshot.wireframes.filterIsInstance<CapturedWireframe.Shape>().map { it.bounds })
            .containsExactly(fakeLeft, fakeRight)
    }

    private fun copiedWindow(identity: CapturedIdentity): CapturedNativeWindow = CapturedNativeWindow(
        fakeDensity,
        listOf(
            CapturedNativeView(
                identity = identity,
                parentIndex = -1,
                bounds = CapturedBounds(0L, 0L, 300L, 300L),
                alpha = 1.0,
                viewData = mockNativeData,
                clipToBounds = false,
                explicitClip = null,
                childPaddingClip = null
            )
        )
    )

    private fun nestedSnapshotInput(depth: Int): CapturedNativeSnapshot {
        var nested: CapturedNativeWindow? = null
        for (level in depth downTo 0) {
            val rootIdentity = if (level == 0) {
                fakeWindowIdentity
            } else {
                fakeFactory.composeNode(fakeFactory.composeHost(fakeWindowIdentity, "host-${level - 1}"), "interop")
            }
            val root = CapturedNativeView(
                identity = rootIdentity,
                parentIndex = -1,
                bounds = fakeContentBounds,
                alpha = 1.0,
                viewData = if (nested ==
                    null
                ) {
                    mockNativeData
                } else {
                    CapturedViewData.Mapped(CapturedViewMapperResult.None)
                },
                clipToBounds = false,
                explicitClip = null,
                childPaddingClip = null,
                kind = if (level == 0) CapturedLayerKind.WINDOW_ROOT else CapturedLayerKind.NATIVE_VIEW
            )
            val views = if (nested == null) {
                listOf(root)
            } else {
                val host = root.copy(
                    identity = fakeFactory.composeHost(fakeWindowIdentity, "host-$level"),
                    parentIndex = 0,
                    kind = CapturedLayerKind.COMPOSE_HOST,
                    composition = CapturedComposition(
                        CompositionHostDecomposeResult(
                            listOf(CapturedChild.Layer(nested.views.first().identity)),
                            emptyList(),
                            emptyList(),
                            emptyMap()
                        ),
                        listOf(nested),
                        fakeFactory.layer(
                            fakeFactory.composeHost(fakeWindowIdentity, "host-$level"),
                            "composition-content"
                        )
                    )
                )
                listOf(root, host)
            }
            nested = CapturedNativeWindow(fakeDensity, views)
        }
        return CapturedNativeSnapshot(
            fakeGeneration.id,
            fakeFactory.scope,
            listOf(checkNotNull(nested)),
            CapturedViewportSize(0L, 0L)
        )
    }

    private fun snapshotInput(
        restrictiveHostClip: Boolean = false,
        hostAlpha: Double = 1.0,
        explicitHostClip: CapturedBounds? = null
    ): CapturedNativeSnapshot {
        val root = CapturedNativeView(
            identity = fakeWindowIdentity,
            parentIndex = -1,
            bounds = CapturedBounds(0, 0, 300, 300),
            alpha = 1.0,
            viewData = CapturedViewData.Mapped(CapturedViewMapperResult.None),
            clipToBounds = true,
            explicitClip = null,
            childPaddingClip = null
        )
        val host = CapturedNativeView(
            identity = fakeHostIdentity,
            parentIndex = 0,
            bounds = CapturedBounds(50, 50, 100, 100),
            alpha = hostAlpha,
            viewData = CapturedViewData.Mapped(CapturedViewMapperResult.None),
            clipToBounds = false,
            explicitClip = explicitHostClip ?: if (restrictiveHostClip) CapturedBounds(70, 50, 60, 100) else null,
            childPaddingClip = if (restrictiveHostClip) CapturedBounds(60, 50, 80, 100) else null,
            kind = CapturedLayerKind.COMPOSE_HOST,
            composition = compositionInput()
        )
        return CapturedNativeSnapshot(
            fakeGeneration.id,
            fakeFactory.scope,
            listOf(CapturedNativeWindow(fakeDensity, listOf(root, host))),
            CapturedViewportSize(0L, 0L)
        )
    }

    private fun compositionInput(): CapturedComposition {
        val shape = CapturedWireframe.Shape(
            fakeFactory.shapeWireframe(fakeNodeIdentity),
            fakeContentBounds,
            clip = CapturedClip(top = 2, left = 15)
        )
        val node = CapturedLayer(
            fakeNodeIdentity,
            CapturedLayerKind.COMPOSE_NODE,
            fakeContentBounds,
            listOf(CapturedChild.Wireframe(shape.identity))
        )
        val native = CapturedNativeView(
            identity = fakeInteropIdentity,
            parentIndex = -1,
            bounds = fakeContentBounds,
            alpha = 1.0,
            viewData = mockNativeData,
            clipToBounds = false,
            explicitClip = null,
            childPaddingClip = null,
            kind = CapturedLayerKind.NATIVE_VIEW
        )
        return CapturedComposition(
            CompositionHostDecomposeResult(
                listOf(CapturedChild.Layer(fakeNodeIdentity), CapturedChild.Layer(fakeInteropIdentity)),
                listOf(node),
                listOf(shape),
                emptyMap()
            ),
            listOf(CapturedNativeWindow(fakeDensity, listOf(native))),
            fakeContentIdentity
        )
    }
}
