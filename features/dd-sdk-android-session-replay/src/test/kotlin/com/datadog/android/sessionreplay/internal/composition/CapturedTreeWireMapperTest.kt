/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedChild
import com.datadog.android.internal.sessionreplay.composition.CapturedClip
import com.datadog.android.internal.sessionreplay.composition.CapturedCompositeOperation
import com.datadog.android.internal.sessionreplay.composition.CapturedFillRule
import com.datadog.android.internal.sessionreplay.composition.CapturedModifier
import com.datadog.android.internal.sessionreplay.composition.CapturedShapeBorder
import com.datadog.android.internal.sessionreplay.composition.CapturedShapeStyle
import com.datadog.android.internal.sessionreplay.composition.CapturedTextStyle
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.processor.MutationResolver
import com.datadog.android.sessionreplay.model.MobileSegment
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@ExtendWith(ForgeExtension::class, MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class CapturedTreeWireMapperTest {

    @Forgery
    lateinit var fakeTree: CompositionTestTree

    @StringForgery(regex = "[0-9a-f]{32}")
    lateinit var fakeResourceId: String

    private lateinit var testedMapper: DefaultCapturedTreeWireMapper

    @Mock
    lateinit var mockValidator: CapturedTreeValidator

    @Mock
    lateinit var mockMutationResolver: MutationResolver

    @BeforeEach
    fun `set up`() {
        whenever(mockValidator.validate(any<CapturedFullSnapshot>())).thenReturn(CaptureValidationResult.Valid)
        whenever(mockValidator.validate(any<CapturedMutationSet>(), any())).thenReturn(CaptureValidationResult.Valid)
        testedMapper = DefaultCapturedTreeWireMapper(mockValidator, mockMutationResolver)
    }

    @Test
    fun `M preserve wireframes and tree W mapFullSnapshot`() {
        // When
        val result = testedMapper.mapFullSnapshot(fakeTree.snapshot)

        // Then
        val record = (result as CaptureWireMappingResult.Success).value
        assertThat(record.timestamp).isEqualTo(fakeTree.snapshot.timestamp)
        val fakeBounds = (fakeTree.wireframe as CapturedWireframe.Shape).bounds
        assertThat(record.data.wireframes.single()).isEqualTo(
            MobileSegment.Wireframe.ShapeWireframe(
                id = fakeTree.wireframeIdentity.wireId,
                x = fakeBounds.x,
                y = fakeBounds.y,
                width = fakeBounds.width,
                height = fakeBounds.height
            )
        )
        val tree = checkNotNull(record.data.compositionTree) { "Expected a mapped composition tree" }
        val root = checkNotNull(tree.root) { "Expected the mapped tree root" }
        val layers = checkNotNull(tree.layers) { "Expected mapped tree layers" }
        assertThat(root.id).isEqualTo(fakeTree.root.identity.wireId)
        assertThat(layers.map { it.id })
            .containsExactly(fakeTree.layer.identity.wireId)
        assertThat(record.toJson().asJsonObject.getAsJsonObject("data").has("compositionTree")).isTrue
    }

    @Test
    fun `M serialize padded image and clip W mapFullSnapshot { owning layer retains actual bounds }`() {
        // Given
        val fakeBounds = CapturedBounds(16, 194, 379, 2)
        val fakeIdentity = fakeTree.factory.imageWireframe(fakeTree.layer.identity)
        val fakePixel = CapturedWireframe.Pixel(
            fakeIdentity,
            fakeBounds.copy(height = 16),
            clip = CapturedClip(bottom = 14),
            resource = PixelResource.Resolved("padded-stripe", "image/webp")
        )
        val fakeLayer = fakeTree.layer.copy(
            bounds = fakeBounds,
            children = listOf(CapturedChild.Wireframe(fakeIdentity))
        )
        val fakeSnapshot = fakeTree.snapshot.copy(
            root = fakeTree.root.copy(bounds = CapturedBounds(0, 0, 411, 923)),
            layers = listOf(fakeLayer),
            wireframes = listOf(fakePixel)
        )

        // When
        val result = testedMapper.mapFullSnapshot(fakeSnapshot)

        // Then
        val record = (result as CaptureWireMappingResult.Success).value
        val image = record.data.wireframes.single() as MobileSegment.Wireframe.ImageWireframe
        assertThat(image.y).isEqualTo(194)
        assertThat(image.height).isEqualTo(16)
        assertThat(image.clip?.bottom).isEqualTo(14)
        assertThat(record.data.compositionTree!!.layers!!.single().height).isEqualTo(2)
        val serialized = record.toJson().asJsonObject.getAsJsonObject("data")
            .getAsJsonArray("wireframes").single().asJsonObject
        assertThat(serialized.getAsJsonObject("clip").get("bottom").asLong).isEqualTo(14)
    }

    @Test
    fun `M preserve modifier ordering W mapFullSnapshot`() {
        // Given
        val fakeModifiers = listOf(
            CapturedModifier.Clip("M0 0", CapturedFillRule.EVEN_ODD),
            CapturedModifier.Opacity(0.5),
            CapturedModifier.ColorMatrix(List(20) { it.toDouble() }),
            CapturedModifier.GaussianBlur(2.0),
            CapturedModifier.Shadow("#AABBCC", 1.0, 2.0, 3.0),
            CapturedModifier.BrightnessBias(0.25),
            CapturedModifier.Saturate(1.5),
            CapturedModifier.MaskImage(fakeResourceId)
        )
        val fakeLayer = fakeTree.layer.copy(
            modifiers = fakeModifiers,
            compositeOperation = CapturedCompositeOperation.DESTINATION_IN
        )

        // When
        val result = testedMapper.mapFullSnapshot(fakeTree.snapshot.copy(layers = listOf(fakeLayer)))

        // Then
        val record = (result as CaptureWireMappingResult.Success).value
        val wireLayer = checkNotNull(record.data.compositionTree?.layers?.single()) {
            "Expected one mapped composition layer"
        }
        assertThat(wireLayer.modifiers).containsExactly(
            MobileSegment.CompositionLayerModifier.CompositionLayerClipModifier(
                path = "M0 0",
                fillRule = MobileSegment.FillRule.EVENODD
            ),
            MobileSegment.CompositionLayerModifier.CompositionLayerOpacityModifier(0.5),
            MobileSegment.CompositionLayerModifier.CompositionLayerColorMatrixModifier(
                List(20) { it.toDouble() }
            ),
            MobileSegment.CompositionLayerModifier.CompositionLayerGaussianBlurModifier(2.0),
            MobileSegment.CompositionLayerModifier.CompositionLayerShadowModifier(
                color = "#AABBCC",
                offsetX = 1.0,
                offsetY = 2.0,
                radius = 3.0
            ),
            MobileSegment.CompositionLayerModifier.CompositionLayerBrightnessBiasModifier(0.25),
            MobileSegment.CompositionLayerModifier.CompositionLayerSaturateModifier(1.5),
            MobileSegment.CompositionLayerModifier.CompositionLayerMaskImageModifier(fakeResourceId)
        )
        assertThat(wireLayer.compositeOperation).isEqualTo(MobileSegment.CompositeOperation.DESTINATIONIN)
    }

    @Test
    fun `M preserve ordered children W mapMutation`() {
        // Given
        val fakeSecondIdentity = fakeTree.factory.placeholderWireframe(fakeTree.layer.identity)
        val fakeSecondWireframe = CapturedWireframe.PrivacyPlaceholder(
            identity = fakeSecondIdentity,
            bounds = CapturedBounds(5, 6, 7, 8)
        )
        val fakeBase = fakeTree.snapshotWithWireframes(fakeTree.wireframe, fakeSecondWireframe)
        val fakeUpdate = CapturedLayerUpdate(
            identity = fakeTree.layer.identity,
            children = CapturedChange.Set(
                listOf(CapturedChild.Wireframe(fakeSecondIdentity), CapturedChild.Wireframe(fakeTree.wireframeIdentity))
            ),
            modifiers = CapturedChange.Set(emptyList())
        )
        val fakeMutation = CapturedMutationSet(
            timestamp = fakeTree.snapshot.timestamp + 1L,
            scope = fakeTree.scope,
            updates = CapturedChange.Set(listOf(fakeUpdate))
        )

        // When
        val result = testedMapper.mapMutation(fakeMutation, fakeBase)

        // Then
        val record = (result as CaptureWireMappingResult.Success).value
        val data = record.data as MobileSegment.MobileIncrementalData.CompositionTreeMutationData
        val mappedUpdate = checkNotNull(data.updates) { "Expected mapped layer updates" }.single()
        val children = checkNotNull(mappedUpdate.children) { "Expected an explicit children update" }
        assertThat(children.map { it.id })
            .containsExactly(fakeSecondIdentity.wireId, fakeTree.wireframeIdentity.wireId)
        assertThat(mappedUpdate.modifiers).isEmpty()
        assertThat(mappedUpdate.x).isNull()
        assertThat(data.adds).isNull()
        assertThat(data.removes).isNull()
    }

    @Test
    fun `M preserve absent and explicit empty fields W mapMutation`() {
        // Given
        val fakeMutation = CapturedMutationSet(
            timestamp = fakeTree.snapshot.timestamp + 1L,
            scope = fakeTree.scope,
            adds = CapturedChange.Set(emptyList()),
            removes = CapturedChange.Set(emptyList())
        )

        // When
        val result = testedMapper.mapMutation(fakeMutation, fakeTree.snapshot)

        // Then
        val record = (result as CaptureWireMappingResult.Success).value
        val data = record.data as MobileSegment.MobileIncrementalData.CompositionTreeMutationData
        assertThat(data.adds).isEmpty()
        assertThat(data.removes).isEmpty()
        assertThat(data.updates).isNull()
        assertThat(data.root).isNull()
    }

    @Test
    fun `M map resolved pixels and privacy placeholders W mapFullSnapshot`() {
        // Given
        val fakePixelIdentity = fakeTree.factory.imageWireframe(fakeTree.layer.identity)
        val fakePlaceholderIdentity = fakeTree.factory.placeholderWireframe(fakeTree.layer.identity)
        val fakePixelBounds = CapturedBounds(1, 2, 3, 4)
        val fakePlaceholderBounds = CapturedBounds(5, 6, 7, 8)
        val fakePixel = CapturedWireframe.Pixel(
            identity = fakePixelIdentity,
            bounds = fakePixelBounds,
            resource = PixelResource.Resolved(fakeResourceId, "image/webp")
        )
        val fakePlaceholder = CapturedWireframe.PrivacyPlaceholder(
            identity = fakePlaceholderIdentity,
            bounds = fakePlaceholderBounds,
            label = "Image"
        )
        val fakeSnapshot = fakeTree.snapshotWithWireframes(fakePixel, fakePlaceholder)

        // When
        val result = testedMapper.mapFullSnapshot(fakeSnapshot)

        // Then
        val wireframes = (result as CaptureWireMappingResult.Success).value.data.wireframes
        assertThat(wireframes).containsExactly(
            MobileSegment.Wireframe.ImageWireframe(
                id = fakePixelIdentity.wireId,
                x = fakePixelBounds.x,
                y = fakePixelBounds.y,
                width = fakePixelBounds.width,
                height = fakePixelBounds.height,
                resourceId = fakeResourceId,
                mimeType = "image/webp"
            ),
            MobileSegment.Wireframe.PlaceholderWireframe(
                id = fakePlaceholderIdentity.wireId,
                x = fakePlaceholderBounds.x,
                y = fakePlaceholderBounds.y,
                width = fakePlaceholderBounds.width,
                height = fakePlaceholderBounds.height,
                label = "Image"
            )
        )
    }

    @Test
    fun `M map cleared composite operation to source over W mapMutation`() {
        // Given
        val fakeBase = fakeTree.snapshot.copy(
            layers = listOf(
                fakeTree.layer.copy(compositeOperation = CapturedCompositeOperation.DESTINATION_IN)
            )
        )
        val fakeMutation = CapturedMutationSet(
            timestamp = fakeTree.snapshot.timestamp + 1L,
            scope = fakeTree.scope,
            updates = CapturedChange.Set(
                listOf(
                    CapturedLayerUpdate(
                        identity = fakeTree.layer.identity,
                        compositeOperation = CapturedChange.Set(null)
                    )
                )
            )
        )

        // When
        val result = testedMapper.mapMutation(fakeMutation, fakeBase)

        // Then
        val record = (result as CaptureWireMappingResult.Success).value
        val data = record.data as MobileSegment.MobileIncrementalData.CompositionTreeMutationData
        val update = checkNotNull(data.updates) { "Expected a mapped layer update" }.single()
        assertThat(update.compositeOperation)
            .isEqualTo(MobileSegment.CompositeOperation.SOURCEOVER)
    }

    @Test
    fun `M map complete added layers W mapMutation`() {
        // Given
        val fakeAddedIdentity = fakeTree.factory.layer(fakeTree.window, fakeTree.layer.identity.localId + "-added")
        val fakeAddedLayer = fakeTree.layer.copy(identity = fakeAddedIdentity)
        val fakeReplacementRoot = fakeTree.root.copy(
            children = listOf(
                CapturedChild.Layer(fakeTree.layer.identity),
                CapturedChild.Layer(fakeAddedIdentity)
            )
        )
        val fakeMutation = CapturedMutationSet(
            timestamp = fakeTree.snapshot.timestamp + 1L,
            scope = fakeTree.scope,
            root = CapturedChange.Set(fakeReplacementRoot),
            adds = CapturedChange.Set(listOf(fakeAddedLayer)),
            updates = CapturedChange.Set(
                listOf(
                    CapturedLayerUpdate(
                        identity = fakeTree.layer.identity,
                        children = CapturedChange.Set(emptyList())
                    )
                )
            )
        )

        // When
        val result = testedMapper.mapMutation(fakeMutation, fakeTree.snapshot)

        // Then
        val record = (result as CaptureWireMappingResult.Success).value
        val data = record.data as MobileSegment.MobileIncrementalData.CompositionTreeMutationData
        val addedLayer = checkNotNull(data.adds) { "Expected a mapped added layer" }.single()
        val children = checkNotNull(addedLayer.children) { "Expected the added layer's children" }
        assertThat(addedLayer.id).isEqualTo(fakeAddedIdentity.wireId)
        assertThat(children.single().id)
            .isEqualTo(fakeTree.wireframeIdentity.wireId)
    }

    @Test
    fun `M map removed layer identities W mapMutation`() {
        // Given
        val fakeRemovedIdentity = fakeTree.factory.layer(fakeTree.window, fakeTree.layer.identity.localId + "-removed")
        val fakeRemovedLayer = fakeTree.layer.copy(identity = fakeRemovedIdentity, children = emptyList())
        val fakeBase = fakeTree.snapshot.copy(
            root = fakeTree.root.copy(
                children = listOf(
                    CapturedChild.Layer(fakeTree.layer.identity),
                    CapturedChild.Layer(fakeRemovedIdentity)
                )
            ),
            layers = listOf(fakeTree.layer, fakeRemovedLayer)
        )
        val fakeMutation = CapturedMutationSet(
            timestamp = fakeTree.snapshot.timestamp + 1L,
            scope = fakeTree.scope,
            root = CapturedChange.Set(fakeTree.root),
            removes = CapturedChange.Set(listOf(fakeRemovedIdentity))
        )

        // When
        val result = testedMapper.mapMutation(fakeMutation, fakeBase)

        // Then
        val record = (result as CaptureWireMappingResult.Success).value
        val data = record.data as MobileSegment.MobileIncrementalData.CompositionTreeMutationData
        assertThat(data.removes).containsExactly(fakeRemovedIdentity.wireId)
    }

    @Test
    fun `M map webview wireframe with slotId equal to wire id W mapFullSnapshot`() {
        // Given
        val fakeWebViewIdentity = fakeTree.factory.webViewWireframe(fakeTree.layer.identity, slotId = 42L)
        val fakeLayer = fakeTree.layer.copy(children = listOf(CapturedChild.Wireframe(fakeWebViewIdentity)))
        val fakeBounds = CapturedBounds(1, 2, 3, 4)
        val fakeWebViewWireframe = CapturedWireframe.WebView(
            identity = fakeWebViewIdentity,
            bounds = fakeBounds,
            isVisible = true
        )
        val fakeSnapshot = fakeTree.snapshot.copy(layers = listOf(fakeLayer), wireframes = listOf(fakeWebViewWireframe))

        // When
        val result = testedMapper.mapFullSnapshot(fakeSnapshot)

        // Then
        val wireframe = (result as CaptureWireMappingResult.Success).value.data.wireframes.single()
            as MobileSegment.Wireframe.WebviewWireframe
        assertThat(wireframe.id).isEqualTo(fakeWebViewIdentity.wireId)
        assertThat(wireframe.slotId).isEqualTo(fakeWebViewIdentity.wireId.toString())
        assertThat(wireframe.isVisible).isTrue()
        assertThat(wireframe.width).isEqualTo(fakeBounds.width)
        assertThat(wireframe.height).isEqualTo(fakeBounds.height)
    }

    @Test
    fun `M return structured failures W mapMutation { invalid mutation }`() {
        // Given
        val fakeUnknownIdentity = fakeTree.factory.layer(fakeTree.window, fakeTree.layer.identity.localId + "-unknown")
        val fakeMutation = CapturedMutationSet(
            timestamp = fakeTree.snapshot.timestamp + 1L,
            scope = fakeTree.scope,
            removes = CapturedChange.Set(listOf(fakeUnknownIdentity))
        )

        whenever(mockValidator.validate(fakeMutation, fakeTree.snapshot)).thenReturn(
            CaptureValidationResult.Invalid(
                listOf(
                    CaptureValidationFailure(CaptureValidationErrorCode.UNKNOWN_MUTATION_TARGET, fakeUnknownIdentity)
                )
            )
        )

        // When
        val result = testedMapper.mapMutation(fakeMutation, fakeTree.snapshot)

        // Then
        verify(mockValidator).validate(fakeMutation, fakeTree.snapshot)
        assertThat(result).isInstanceOf(CaptureWireMappingResult.Invalid::class.java)
        assertThat((result as CaptureWireMappingResult.Invalid).failures.map { it.code })
            .containsExactly(CaptureValidationErrorCode.UNKNOWN_MUTATION_TARGET)
    }

    @Test
    fun `M return structured failures W mapFullSnapshot { invalid snapshot }`() {
        // Given
        val fakeSnapshot = fakeTree.snapshot.copy(root = null)

        whenever(mockValidator.validate(fakeSnapshot)).thenReturn(
            CaptureValidationResult.Invalid(listOf(CaptureValidationFailure(CaptureValidationErrorCode.MISSING_ROOT)))
        )

        // When
        val result = testedMapper.mapFullSnapshot(fakeSnapshot)

        // Then
        verify(mockValidator).validate(fakeSnapshot)
        assertThat(result).isInstanceOf(CaptureWireMappingResult.Invalid::class.java)
        assertThat((result as CaptureWireMappingResult.Invalid).failures.map { it.code })
            .containsExactly(CaptureValidationErrorCode.MISSING_ROOT)
    }

    @Test
    fun `M return a successful no-op W mapWireframeMutation() { nothing changed }`(forge: Forge) {
        // Given
        val tree = forge.aCompositionTestTree()
        val fakeShape = tree.wireframe as CapturedWireframe.Shape
        val fakeWireframe = MobileSegment.Wireframe.ShapeWireframe(
            id = fakeShape.identity.wireId,
            x = fakeShape.bounds.x,
            y = fakeShape.bounds.y,
            width = fakeShape.bounds.width,
            height = fakeShape.bounds.height
        )

        // When
        val result = testedMapper.mapWireframeMutation(tree.snapshot, tree.snapshot)

        // Then
        verify(mockMutationResolver).resolveMutations(listOf(fakeWireframe), listOf(fakeWireframe))
        assertThat(result).isEqualTo(CaptureWireMappingResult.Success(null))
    }

    @Test
    fun `M map changed bounds before delegating W mapWireframeMutation()`(
        @LongForgery fakeX: Long,
        @LongForgery fakeY: Long,
        @LongForgery(min = 0L) fakeWidth: Long,
        @LongForgery(min = 0L) fakeHeight: Long,
        @LongForgery fakeTimestamp: Long,
        @Forgery fakeMutationData: MobileSegment.MobileIncrementalData.MobileMutationData,
        forge: Forge
    ) {
        // Given
        val tree = forge.aCompositionTestTree()
        val fakeShape = tree.wireframe as CapturedWireframe.Shape
        val fakeCurrent = tree.snapshot.copy(
            timestamp = fakeTimestamp,
            wireframes = listOf(fakeShape.copy(bounds = CapturedBounds(fakeX, fakeY, fakeWidth, fakeHeight)))
        )
        val fakePreviousModel = MobileSegment.Wireframe.ShapeWireframe(
            id = fakeShape.identity.wireId,
            x = fakeShape.bounds.x,
            y = fakeShape.bounds.y,
            width = fakeShape.bounds.width,
            height = fakeShape.bounds.height
        )
        val fakeCurrentModel = fakePreviousModel.copy(x = fakeX, y = fakeY, width = fakeWidth, height = fakeHeight)
        whenever(mockMutationResolver.resolveMutations(listOf(fakePreviousModel), listOf(fakeCurrentModel)))
            .thenReturn(fakeMutationData)

        // When
        val result = testedMapper.mapWireframeMutation(tree.snapshot, fakeCurrent)

        // Then
        verify(mockMutationResolver).resolveMutations(listOf(fakePreviousModel), listOf(fakeCurrentModel))
        assertThat(result).isEqualTo(
            CaptureWireMappingResult.Success(
                MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord(fakeTimestamp, fakeMutationData)
            )
        )
    }

    @Test
    fun `M preserve resolver inputs and result W mapWireframeMutation() { added removed and reordered }`(
        @Forgery fakeMutationData: MobileSegment.MobileIncrementalData.MobileMutationData
    ) {
        // Given
        val fakeShape = fakeTree.wireframe as CapturedWireframe.Shape
        val fakeWireframes = listOf("removed", "first", "second", "added").map { key ->
            fakeShape.copy(identity = fakeTree.factory.shapeWireframe(fakeTree.factory.layer(fakeTree.window, key)))
        }
        val fakePreviousWireframes = fakeWireframes.take(3)
        val fakeCurrentWireframes = listOf(fakeWireframes[2], fakeWireframes[3], fakeWireframes[1])
        val fakePrevious = fakeTree.snapshotWithWireframes(*fakePreviousWireframes.toTypedArray())
        val fakeCurrent = fakeTree.snapshotWithWireframes(*fakeCurrentWireframes.toTypedArray())
            .copy(timestamp = fakePrevious.timestamp + 1)
        val fakeWireModels = fakeWireframes.map { wireframe ->
            MobileSegment.Wireframe.ShapeWireframe(
                id = wireframe.identity.wireId,
                x = wireframe.bounds.x,
                y = wireframe.bounds.y,
                width = wireframe.bounds.width,
                height = wireframe.bounds.height
            )
        }
        val fakePreviousModels = fakeWireModels.take(3)
        val fakeCurrentModels = listOf(fakeWireModels[2], fakeWireModels[3], fakeWireModels[1])
        whenever(mockMutationResolver.resolveMutations(fakePreviousModels, fakeCurrentModels))
            .thenReturn(fakeMutationData)

        // When
        val result = testedMapper.mapWireframeMutation(fakePrevious, fakeCurrent)

        // Then
        verify(mockMutationResolver).resolveMutations(fakePreviousModels, fakeCurrentModels)
        assertThat(result).isEqualTo(
            CaptureWireMappingResult.Success(
                MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord(fakeCurrent.timestamp, fakeMutationData)
            )
        )
    }

    @Test
    fun `M map added wireframes before delegating W mapWireframeMutation()`(
        @LongForgery fakeX: Long,
        @LongForgery fakeY: Long,
        @LongForgery(min = 0L) fakeWidth: Long,
        @LongForgery(min = 0L) fakeHeight: Long,
        @Forgery fakeMutationData: MobileSegment.MobileIncrementalData.MobileMutationData,
        forge: Forge
    ) {
        // Given
        val tree = forge.aCompositionTestTree()
        val newIdentity = tree.factory.placeholderWireframe(tree.layer.identity)
        val newWireframe = CapturedWireframe.PrivacyPlaceholder(
            identity = newIdentity,
            bounds = CapturedBounds(fakeX, fakeY, fakeWidth, fakeHeight)
        )
        val current = tree.snapshot.copy(wireframes = tree.snapshot.wireframes + newWireframe)
        whenever(mockMutationResolver.resolveMutations(any(), any())).thenReturn(fakeMutationData)

        // When
        val result = testedMapper.mapWireframeMutation(tree.snapshot, current)

        // Then
        val fakePreviousModels = argumentCaptor<List<MobileSegment.Wireframe>>()
        val fakeCurrentModels = argumentCaptor<List<MobileSegment.Wireframe>>()
        verify(mockMutationResolver).resolveMutations(fakePreviousModels.capture(), fakeCurrentModels.capture())
        assertThat(fakeCurrentModels.firstValue).containsExactly(
            fakePreviousModels.firstValue.single(),
            MobileSegment.Wireframe.PlaceholderWireframe(
                id = newIdentity.wireId,
                x = fakeX,
                y = fakeY,
                width = fakeWidth,
                height = fakeHeight
            )
        )
        assertThat(result).isEqualTo(
            CaptureWireMappingResult.Success(
                MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord(current.timestamp, fakeMutationData)
            )
        )
    }

    @Test
    fun `M report invalid W mapWireframeMutation() { a wireframe changes type with the same id }`() {
        // Given
        val replacement = CapturedWireframe.PrivacyPlaceholder(
            identity = fakeTree.wireframeIdentity,
            bounds = fakeTree.wireframe.bounds
        )
        val current = fakeTree.snapshot.copy(wireframes = listOf(replacement))

        // When
        val result = testedMapper.mapWireframeMutation(fakeTree.snapshot, current)

        // Then
        assertThat(result).isEqualTo(
            CaptureWireMappingResult.Invalid(
                listOf(
                    CaptureValidationFailure(CaptureValidationErrorCode.WIREFRAME_TYPE_CHANGED, replacement.identity)
                )
            )
        )
        verifyNoInteractions(mockMutationResolver)
    }

    @Test
    fun `M report invalid W mapWireframeMutation() { a wireframe still has an unresolved pixel resource }`(
        @LongForgery fakeX: Long,
        @LongForgery fakeY: Long,
        @LongForgery(min = 0L) fakeWidth: Long,
        @LongForgery(min = 0L) fakeHeight: Long,
        forge: Forge
    ) {
        // Given
        val tree = forge.aCompositionTestTree()
        val unresolvedPixel = CapturedWireframe.Pixel(
            identity = tree.factory.imageWireframe(tree.layer.identity),
            bounds = CapturedBounds(fakeX, fakeY, fakeWidth, fakeHeight),
            resource = PixelResource.Unresolved
        )
        val current = tree.snapshot.copy(wireframes = tree.snapshot.wireframes + unresolvedPixel)

        // When
        val result = testedMapper.mapWireframeMutation(tree.snapshot, current)

        // Then
        assertThat(result).isEqualTo(
            CaptureWireMappingResult.Invalid(
                listOf(
                    CaptureValidationFailure(
                        CaptureValidationErrorCode.UNRESOLVED_PIXEL_RESOURCE,
                        unresolvedPixel.identity
                    )
                )
            )
        )
        verifyNoInteractions(mockMutationResolver)
    }

    @Test
    fun `M return structured failure W mapFullSnapshot { validator accepts unresolved pixel }`() {
        // Given
        val fakeUnresolvedPixel = CapturedWireframe.Pixel(
            identity = fakeTree.wireframeIdentity,
            bounds = CapturedBounds(1, 2, 3, 4),
            resource = PixelResource.Unresolved
        )

        // When
        val result = testedMapper.mapFullSnapshot(fakeTree.snapshot.copy(wireframes = listOf(fakeUnresolvedPixel)))

        // Then
        assertThat(result).isEqualTo(
            CaptureWireMappingResult.Invalid(
                listOf(
                    CaptureValidationFailure(
                        CaptureValidationErrorCode.UNRESOLVED_PIXEL_RESOURCE,
                        fakeTree.wireframeIdentity
                    )
                )
            )
        )
    }

    @Test
    fun `M reject invalid current definitions W mapWireframeMutation()`() {
        // Given
        val shape = fakeTree.wireframe as CapturedWireframe.Shape
        val invalidSnapshots = listOf(
            fakeTree.snapshotWithWireframes(shape.copy(bounds = shape.bounds.copy(width = -1))),
            fakeTree.snapshotWithWireframes(shape.copy(style = CapturedShapeStyle(opacity = 2.0))),
            fakeTree.snapshotWithWireframes(shape, shape)
        )

        // When
        val results = invalidSnapshots.map { testedMapper.mapWireframeMutation(fakeTree.snapshot, it) }

        // Then
        results.forEach { assertThat(it).isInstanceOf(CaptureWireMappingResult.Invalid::class.java) }
        verifyNoInteractions(mockMutationResolver)
    }

    @ParameterizedTest
    @CsvSource("true,false", "false,true", "true,true")
    fun `M reject optional clears and map full state W mapWireframeMutation() + mapFullSnapshot()`(
        fakeClearStyle: Boolean,
        fakeClearBorder: Boolean,
        forge: Forge
    ) {
        // Given
        val fakeStyle = CapturedShapeStyle(backgroundColor = forge.aStringMatching("#[0-9a-f]{8}"))
        val fakeBorder = CapturedShapeBorder(forge.aStringMatching("#[0-9a-f]{8}"), 1L)
        val previous = styledWireframes(fakeStyle, fakeBorder)
        val current = styledWireframes(
            if (fakeClearStyle) null else fakeStyle,
            if (fakeClearBorder) null else fakeBorder
        )
        previous.zip(current).forEach { (oldWireframe, currentWireframe) ->
            val previousSnapshot = fakeTree.snapshotWithWireframes(oldWireframe)
            val currentSnapshot = fakeTree.snapshotWithWireframes(currentWireframe)

            // When
            val mutation = testedMapper.mapWireframeMutation(previousSnapshot, currentSnapshot)
            val full = testedMapper.mapFullSnapshot(currentSnapshot)

            // Then
            assertThat(mutation).isEqualTo(
                CaptureWireMappingResult.Invalid(
                    listOf(
                        CaptureValidationFailure(
                            CaptureValidationErrorCode.WIREFRAME_PROPERTY_CLEARED,
                            currentWireframe.identity
                        )
                    )
                )
            )
            val record = (full as CaptureWireMappingResult.Success).value
            val wireframeJson = record.data.wireframes.single().toJson().asJsonObject
            assertThat(wireframeJson.has("shapeStyle")).isEqualTo(!fakeClearStyle)
            assertThat(wireframeJson.has("border")).isEqualTo(!fakeClearBorder)
        }
        verifyNoInteractions(mockMutationResolver)
    }

    @ParameterizedTest
    @CsvSource("false,false", "false,true", "true,true")
    fun `M delegate mapped optional properties W mapWireframeMutation() { properties are not cleared }`(
        fakeHadProperties: Boolean,
        fakeHasProperties: Boolean,
        @Forgery fakeMutationData: MobileSegment.MobileIncrementalData.MobileMutationData,
        forge: Forge
    ) {
        // Given
        val fakeOldStyle = CapturedShapeStyle(backgroundColor = forge.aStringMatching("#[0-9a-f]{8}"))
        val fakeNewStyle = fakeOldStyle.copy(opacity = 0.5)
        val fakeBorder = CapturedShapeBorder(forge.aStringMatching("#[0-9a-f]{8}"), 1L)
        val previous = styledWireframes(
            if (fakeHadProperties) fakeOldStyle else null,
            if (fakeHadProperties) fakeBorder else null
        )
        val current = styledWireframes(
            if (fakeHasProperties) fakeNewStyle else null,
            if (fakeHasProperties) fakeBorder.copy(width = 2L) else null
        )
        whenever(mockMutationResolver.resolveMutations(any(), any())).thenReturn(fakeMutationData)

        // When
        val results = previous.zip(current).map { (oldWireframe, currentWireframe) ->
            testedMapper.mapWireframeMutation(
                fakeTree.snapshotWithWireframes(oldWireframe),
                fakeTree.snapshotWithWireframes(currentWireframe)
            )
        }

        // Then
        val fakePreviousModels = argumentCaptor<List<MobileSegment.Wireframe>>()
        val fakeCurrentModels = argumentCaptor<List<MobileSegment.Wireframe>>()
        verify(mockMutationResolver, times(current.size))
            .resolveMutations(fakePreviousModels.capture(), fakeCurrentModels.capture())
        results.forEachIndexed { index, result ->
            val fakeOldJson = fakePreviousModels.allValues[index].single().toJson().asJsonObject
            val fakeNewJson = fakeCurrentModels.allValues[index].single().toJson().asJsonObject
            assertThat(fakeOldJson.get("id").asLong).isEqualTo(previous[index].identity.wireId)
            assertThat(fakeNewJson.get("id").asLong).isEqualTo(current[index].identity.wireId)
            assertThat(fakeOldJson.has("shapeStyle")).isEqualTo(fakeHadProperties)
            assertThat(fakeOldJson.has("border")).isEqualTo(fakeHadProperties)
            assertThat(fakeNewJson.has("shapeStyle")).isEqualTo(fakeHasProperties)
            assertThat(fakeNewJson.has("border")).isEqualTo(fakeHasProperties)
            if (fakeHasProperties) {
                assertThat(fakeNewJson.getAsJsonObject("shapeStyle").get("opacity").asDouble).isEqualTo(0.5)
                assertThat(fakeNewJson.getAsJsonObject("border").get("width").asLong).isEqualTo(2L)
            }
            assertThat(result).isEqualTo(
                CaptureWireMappingResult.Success(
                    MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord(
                        fakeTree.snapshot.timestamp,
                        fakeMutationData
                    )
                )
            )
        }
    }

    private fun styledWireframes(
        style: CapturedShapeStyle?,
        border: CapturedShapeBorder?
    ): List<CapturedWireframe> {
        val factory = fakeTree.factory
        val owner = fakeTree.layer.identity
        val bounds = fakeTree.wireframe.bounds
        return listOf(
            CapturedWireframe.Shape(factory.shapeWireframe(owner), bounds, style = style, border = border),
            CapturedWireframe.Text(
                factory.textWireframe(owner),
                bounds,
                style = style,
                border = border,
                text = fakeResourceId,
                textStyle = CapturedTextStyle("sans-serif", 12L, "#000000FF")
            ),
            CapturedWireframe.Pixel(
                factory.imageWireframe(owner),
                bounds,
                style = style,
                border = border,
                resource = PixelResource.Resolved(fakeResourceId, "image/webp")
            ),
            CapturedWireframe.WebView(factory.webViewWireframe(owner, 42L), bounds, style = style, border = border)
        )
    }

    private fun CompositionTestTree.snapshotWithWireframes(vararg children: CapturedWireframe): CapturedFullSnapshot =
        snapshot.copy(
            layers = listOf(layer.copy(children = children.map { CapturedChild.Wireframe(it.identity) })),
            wireframes = children.toList()
        )
}
