/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedChild
import com.datadog.android.internal.sessionreplay.composition.CapturedClip
import com.datadog.android.internal.sessionreplay.composition.CapturedLayer
import com.datadog.android.internal.sessionreplay.composition.CapturedLayerKind
import com.datadog.android.internal.sessionreplay.composition.CapturedModifier
import com.datadog.android.internal.sessionreplay.composition.CapturedTextStyle
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.internal.utils.CancellationAwareCallback
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceResolver
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceResolverCallback
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import com.datadog.android.sessionreplay.recorder.privacy.TextDetector
import com.datadog.android.sessionreplay.recorder.wrappers.CanvasWrapper
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Case
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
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
internal class PixelFallbackSnapshotProcessorTest {

    private val mockResourceResolver: ResourceResolver = mock()
    private val mockInternalLogger: InternalLogger = mock()
    private val mockCanvasWrapper: CanvasWrapper = mock()
    private val mockCanvas: Canvas = mock()
    private val fakeScheduler = FakeCaptureTaskScheduler()
    private var fakeNowNs = 0L

    @BeforeEach
    fun setUp() {
        whenever(mockCanvasWrapper.createCanvas(any())).thenReturn(mockCanvas)
    }

    private fun generationContext(deadlineNs: Long): CaptureGenerationContext = CaptureGenerationContext(
        id = 1L,
        startedAtNs = 0L,
        deadlineNs = deadlineNs,
        timeProvider = CaptureTimeProvider { fakeNowNs }
    )

    private class Fixture(scope: String) {
        val identityFactory = DefaultCapturedIdentityFactory(RumViewIdentityScope(scope))
        val ownerIdentity = identityFactory.view(identityFactory.window("window"), "owner")
        val pixelIdentity = identityFactory.imageWireframe(ownerIdentity)
        val bounds = CapturedBounds(0, 0, 100, 100)
        val bitmap: Bitmap = mock()

        val pixelWireframe = CapturedWireframe.Pixel(
            identity = pixelIdentity,
            bounds = bounds,
            resource = PixelResource.Unresolved
        )
        val ownerLayer = CapturedLayer(
            identity = ownerIdentity,
            kind = CapturedLayerKind.NATIVE_VIEW,
            bounds = bounds,
            children = listOf(CapturedChild.Wireframe(pixelIdentity))
        )
        val root = CapturedLayer(
            identity = identityFactory.screenRoot(),
            kind = CapturedLayerKind.SYNTHETIC_SCREEN_ROOT,
            bounds = bounds,
            children = listOf(CapturedChild.Layer(ownerIdentity))
        )
        val snapshot = CapturedFullSnapshot(
            timestamp = 0L,
            scope = RumViewIdentityScope(scope),
            root = root,
            layers = listOf(ownerLayer),
            wireframes = listOf(pixelWireframe),
            viewportSize = CapturedViewportSize(0L, 0L)
        )
        val pending = PendingPixelCapture(pixelIdentity, ownerIdentity, bitmap)
        val pendingSkippingDetection =
            PendingPixelCapture(pixelIdentity, ownerIdentity, bitmap, skipsTextDetection = true)
        val pendingOmittedOnFailure = pending.copy(failure = PixelFailure.OMIT)

        val otherBitmap: Bitmap = mock()
        val otherOwner = identityFactory.view(identityFactory.window("window"), "other-owner")
        val otherPixel = identityFactory.imageWireframe(otherOwner)
        val twoPixelSnapshot =
            snapshot.copy(wireframes = snapshot.wireframes + pixelWireframe.copy(identity = otherPixel))
    }

    @Test
    fun `M select structural fallback W process() { Compose pixels fail after capture }`(
        @StringForgery fakeScope: String,
        @BoolForgery fakeEncodingFailure: Boolean
    ) {
        // Given
        val fakeFixture = Fixture(fakeScope)
        val fakeText = CapturedWireframe.PrivacyPlaceholder(
            fakeFixture.identityFactory.placeholderWireframe(fakeFixture.ownerIdentity),
            fakeFixture.bounds,
            label = "Text"
        )
        val fakeSnapshot = fakeFixture.snapshot.copy(
            layers = listOf(
                fakeFixture.ownerLayer.copy(
                    kind = CapturedLayerKind.COMPOSE_NODE,
                    modifiers = listOf(CapturedModifier.Opacity(0.5)),
                    children = fakeFixture.ownerLayer.children + CapturedChild.Wireframe(fakeText.identity)
                )
            ),
            wireframes = fakeFixture.snapshot.wireframes + fakeText
        )
        stubResolution(null)

        // When
        val processed = process(
            fakeFixture,
            textDetector = if (fakeEncodingFailure) detectedRegion() else null,
            snapshot = fakeSnapshot
        )

        // Then
        assertThat(processed.snapshot.wireframes).containsExactly(fakeText)
        assertThat(processed.snapshot.layers.single().modifiers).containsExactly(CapturedModifier.Opacity(0.5))
        assertThat(
            processed.snapshot.layers.single().children
        ).containsExactly(CapturedChild.Wireframe(fakeText.identity))
    }

    @Test
    fun `M retain fallback W process() { asynchronous detection is unavailable }`(@StringForgery fakeScope: String) {
        // Given
        val fakeFixture = Fixture(fakeScope)
        val fakeFallback = CapturedWireframe.PrivacyPlaceholder(
            fakeFixture.identityFactory.placeholderWireframe(fakeFixture.ownerIdentity),
            fakeFixture.bounds,
            label = "Text"
        )
        val fakeSnapshot = fakeFixture.snapshot.copy(
            layers = listOf(
                fakeFixture.ownerLayer.copy(
                    kind = CapturedLayerKind.COMPOSE_NODE,
                    children = fakeFixture.ownerLayer.children + CapturedChild.Wireframe(fakeFallback.identity)
                )
            ),
            wireframes = fakeFixture.snapshot.wireframes + fakeFallback
        )
        lateinit var fakeDetectionCallback: (TextDetectionOutcome) -> Unit
        val stubDetector = textDetector { _, callback -> fakeDetectionCallback = callback }

        // When
        val processed = process(fakeFixture, textDetector = stubDetector, snapshot = fakeSnapshot)
        fakeDetectionCallback(TextDetectionOutcome.Unavailable)

        // Then
        assertThat(processed.snapshot.wireframes).containsExactly(fakeFallback)
        verifyNoInteractions(mockResourceResolver)
    }

    @Test
    fun `M drop structural alternatives W process() { Compose pixels resolve }`(@StringForgery fakeScope: String) {
        // Given
        val fakeFixture = Fixture(fakeScope)
        val fakeFallbackIdentity = fakeFixture.identityFactory.composeNode(fakeFixture.ownerIdentity, "fallback")
        val fakeText = CapturedWireframe.PrivacyPlaceholder(
            fakeFixture.identityFactory.placeholderWireframe(fakeFallbackIdentity),
            fakeFixture.bounds,
            label = "Text"
        )
        val fakeFallback = CapturedLayer(
            fakeFallbackIdentity,
            CapturedLayerKind.COMPOSE_NODE,
            fakeFixture.bounds,
            listOf(CapturedChild.Wireframe(fakeText.identity))
        )
        val fakeSnapshot = fakeFixture.snapshot.copy(
            layers = listOf(
                fakeFallback,
                fakeFixture.ownerLayer.copy(
                    kind = CapturedLayerKind.COMPOSE_NODE,
                    children = fakeFixture.ownerLayer.children + CapturedChild.Layer(fakeFallbackIdentity),
                    modifiers = listOf(CapturedModifier.Opacity(0.5))
                )
            ),
            wireframes = fakeFixture.snapshot.wireframes + fakeText
        )
        stubResolution(fakeScope)

        // When
        val processed = process(fakeFixture, textDetector = detectedRegion(), snapshot = fakeSnapshot)

        // Then
        assertThat(processed.snapshot.layers).hasSize(1)
        assertThat(
            processed.snapshot.layers.single().children
        ).containsExactly(CapturedChild.Wireframe(fakeFixture.pixelIdentity))
        assertThat(processed.snapshot.layers.single().modifiers).isEmpty()
        assertResolved(processed.snapshot, fakeScope)
    }

    @Test
    fun `M retain readable structural Text W process() { Compose pixels detect text regions }`(
        forge: Forge
    ) {
        // Given
        val fakeOpacity = CapturedModifier.Opacity(forge.aDouble(min = 0.1, max = 0.9))
        val fakeResourceId = forge.anAlphabeticalString()
        val fakeScene = ComposeTextFallbackScene(
            forge = forge,
            text = forge.anAlphabeticalString(case = Case.UPPER),
            modifiers = listOf(fakeOpacity)
        )
        stubResolution(fakeResourceId)

        // When
        val processed = process(
            fakeScene.fixture,
            textDetector = detectedRegion(),
            captures = listOf(fakeScene.pending),
            snapshot = fakeScene.snapshot
        )

        // Then
        assertThat(processed.snapshot.wireframes).containsExactly(fakeScene.textWireframe)
        assertThat(processed.snapshot.layers).hasSize(2)
        val ownerLayer = processed.snapshot.layers.first { it.identity == fakeScene.composeOwnerIdentity }
        assertThat(ownerLayer.children).containsExactly(CapturedChild.Layer(fakeScene.fallbackIdentity))
        assertThat(ownerLayer.modifiers).containsExactly(fakeOpacity)
        verifyNoInteractions(mockCanvasWrapper)
        verifyNoInteractions(mockResourceResolver)
    }

    @Test
    fun `M select resolved pixels W process() { Compose readable Text fallback and no detected regions }`(
        forge: Forge
    ) {
        // Given
        val fakeResourceId = forge.anAlphabeticalString()
        val fakeScene = ComposeTextFallbackScene(
            forge = forge,
            text = forge.anAlphabeticalString(case = Case.UPPER)
        )
        stubResolution(fakeResourceId)

        // When
        val processed = process(
            fakeScene.fixture,
            textDetector = textDetector { _, onComplete ->
                onComplete(TextDetectionOutcome.Detected(emptyList()))
            },
            captures = listOf(fakeScene.pending),
            snapshot = fakeScene.snapshot
        )

        // Then
        assertThat(processed.snapshot.layers).hasSize(1)
        assertResolved(processed.snapshot, fakeResourceId)
    }

    @ParameterizedTest
    @ValueSource(strings = ["xxxxxx", "xxx xxx", "***", "   "])
    fun `M select resolved pixels W process() { Compose non-readable Text fallback and detected regions }`(
        fakeNonReadableText: String,
        forge: Forge
    ) {
        // Given
        val fakeResourceId = forge.anAlphabeticalString()
        val fakeScene = ComposeTextFallbackScene(
            forge = forge,
            text = fakeNonReadableText
        )
        stubResolution(fakeResourceId)

        // When
        val processed = process(
            fakeScene.fixture,
            textDetector = detectedRegion(),
            captures = listOf(fakeScene.pending),
            snapshot = fakeScene.snapshot
        )

        // Then
        verify(mockCanvas).drawRect(eq(Rect(0, 0, 5, 5)), any<Paint>())
        assertThat(processed.snapshot.layers).hasSize(1)
        assertResolved(processed.snapshot, fakeResourceId)
    }

    @Test
    fun `M complete immediately W process { no pending captures }`(@StringForgery fakeScope: String) {
        // Given
        val fixture = Fixture(fakeScope)

        // When
        val processed = process(fixture, textDetector = null, captures = emptyList())

        // Then
        assertThat(processed.work).isEqualTo(CancellableCaptureWork.NONE)
        assertThat(processed.snapshot).isEqualTo(fixture.snapshot)
    }

    @Test
    fun `M skip captures without a wireframe W process { wireframe dropped by construction }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        val fakeSnapshot = fixture.snapshot.copy(wireframes = emptyList())

        // When
        val processed = process(
            fixture,
            textDetector = null,
            captures = listOf(fixture.pendingSkippingDetection),
            snapshot = fakeSnapshot
        )

        // Then
        verifyNoInteractions(mockResourceResolver)
        assertThat(processed.work).isEqualTo(CancellableCaptureWork.NONE)
        assertThat(processed.snapshot).isEqualTo(fakeSnapshot)
    }

    @Test
    fun `M render only visible captures W process() { deferred raster }`(@StringForgery fakeScope: String) {
        // Given
        val fixture = Fixture(fakeScope)
        stubResolution(fakeScope)
        var renders = 0
        val fakePending = fixture.pendingSkippingDetection.copy(
            bitmap = null,
            renderBitmap = {
                renders++
                fixture.bitmap
            }
        )

        // When
        val processed = process(fixture, null, captures = listOf(fakePending))
        process(
            fixture,
            null,
            captures = listOf(fakePending),
            snapshot = fixture.snapshot.copy(wireframes = emptyList())
        )

        // Then
        assertThat(renders).isEqualTo(1)
        assertResolved(processed.snapshot, fakeScope)
        verify(mockResourceResolver).resolveResourceIdFromBitmap(eq(fixture.bitmap), any())
    }

    @Test
    fun `M omit failed deferred raster W process()`(@StringForgery fakeScope: String) {
        // Given
        val fixture = Fixture(fakeScope)
        val fakePending = fixture.pendingSkippingDetection.copy(
            bitmap = null,
            failure = PixelFailure.OMIT,
            renderBitmap = { null }
        )

        // When
        val processed = process(fixture, null, captures = listOf(fakePending))

        // Then
        assertThat(processed.results).hasSize(1)
        assertThat(processed.snapshot.wireframes).isEmpty()
        verifyNoInteractions(mockResourceResolver)
    }

    @Test
    fun `M skip expired render and encoding W process() { fresh request follows expiry }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        stubResolution(fakeScope)
        var renders = 0
        val fakePending = fixture.pendingSkippingDetection.copy(
            bitmap = null,
            renderBitmap = {
                renders++
                fakeNowNs = FAKE_DEADLINE_NS
                fixture.bitmap
            }
        )
        fakeNowNs = FAKE_DEADLINE_NS

        // When
        val expired = process(fixture, null, captures = listOf(fakePending))
        fakeNowNs = 0L
        val expiresDuringRender = process(fixture, null, captures = listOf(fakePending))
        fakeNowNs = 0L
        val fresh = process(fixture, null, captures = listOf(fakePending.copy(renderBitmap = { fixture.bitmap })))

        // Then
        assertThat(renders).isEqualTo(1)
        assertThat(expired.results).hasSize(1)
        assertThat(expiresDuringRender.results).hasSize(1)
        assertResolved(fresh.snapshot, fakeScope)
        verify(mockResourceResolver).resolveResourceIdFromBitmap(eq(fixture.bitmap), any())
    }

    @Test
    fun `M downgrade to a placeholder W process { no text detector configured }`(@StringForgery fakeScope: String) {
        // Given
        val fixture = Fixture(fakeScope)

        // When
        val processed = process(fixture, textDetector = null)

        // Then
        assertThat(fakeScheduler.scheduled).isEmpty()
        val placeholder = processed.snapshot.wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(placeholder.bounds).isEqualTo(fixture.bounds)
        val ownerLayer = processed.snapshot.layers.single { it.identity == fixture.ownerIdentity }
        assertThat(ownerLayer.children).containsExactly(CapturedChild.Wireframe(placeholder.identity))
    }

    @Test
    fun `M drop the wireframe and its reference W process { omitted capture, detector reports Unavailable }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)

        // When
        val processed = process(
            fixture,
            textDetector { _, onComplete -> onComplete(TextDetectionOutcome.Unavailable) },
            captures = listOf(fixture.pendingOmittedOnFailure)
        )

        // Then
        assertThat(processed.snapshot.wireframes).isEmpty()
        val ownerLayer = processed.snapshot.layers.single { it.identity == fixture.ownerIdentity }
        assertThat(ownerLayer.children).isEmpty()
        verify(mockResourceResolver, never()).resolveResourceIdFromBitmap(any(), any())
    }

    @Test
    fun `M cover the placeholder bounds with the visible area W process { placeholder bounds are set }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        val fakePlaceholderBounds = CapturedBounds(5, 5, 50, 50)
        val fakeSnapshot = fixture.snapshot.copy(
            wireframes = listOf(fixture.pixelWireframe.copy(clip = CapturedClip(top = 20, left = 10)))
        )

        // When
        val processed = process(
            fixture,
            textDetector = null,
            captures = listOf(fixture.pending.copy(placeholderBounds = fakePlaceholderBounds)),
            snapshot = fakeSnapshot
        )

        // Then
        val placeholder = processed.snapshot.wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(placeholder.bounds).isEqualTo(fakePlaceholderBounds)
        assertThat(placeholder.clip).isEqualTo(CapturedClip(top = 15, left = 5))
    }

    @Test
    fun `M leave the placeholder unclipped W process { placeholder bounds are inside the unclipped wireframe }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        val fakePlaceholderBounds = CapturedBounds(5, 5, 50, 50)

        // When
        val processed = process(
            fixture,
            textDetector = null,
            captures = listOf(fixture.pending.copy(placeholderBounds = fakePlaceholderBounds))
        )

        // Then
        val placeholder = processed.snapshot.wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(placeholder.bounds).isEqualTo(fakePlaceholderBounds)
        assertThat(placeholder.clip).isNull()
    }

    @Test
    fun `M drop only the omitted capture W process { the timeout passes before the captures start }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)

        // When
        val processed = process(
            fixture,
            textDetector { _, _ -> fakeScheduler.scheduled.single().second() },
            captures = listOf(
                fixture.pendingOmittedOnFailure,
                PendingPixelCapture(fixture.otherPixel, fixture.otherOwner, fixture.otherBitmap)
            ),
            snapshot = fixture.twoPixelSnapshot
        )

        // Then
        val placeholder = processed.snapshot.wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(placeholder.identity).isNotEqualTo(fixture.pixelIdentity)
        val ownerLayer = processed.snapshot.layers.single { it.identity == fixture.ownerIdentity }
        assertThat(ownerLayer.children).isEmpty()
        verify(mockResourceResolver, never()).resolveResourceIdFromBitmap(any(), any())
    }

    @Test
    fun `M resolve the pixel resource W process { capture skips text detection, no detector configured }`(
        @StringForgery fakeScope: String,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        stubResolution(fakeResourceId)

        // When
        val processed = process(fixture, textDetector = null, captures = listOf(fixture.pendingSkippingDetection))

        // Then
        assertResolved(processed.snapshot, fakeResourceId)
    }

    @Test
    fun `M downgrade to a placeholder W process { detector reports Unavailable }`(@StringForgery fakeScope: String) {
        // Given
        val fixture = Fixture(fakeScope)

        // When
        val processed = process(fixture, textDetector { _, onComplete -> onComplete(TextDetectionOutcome.Unavailable) })

        // Then
        assertPlaceholderWithoutUpload(processed.snapshot)
    }

    @Test
    fun `M paint the regions then resolve the pixel resource W process { text detected }`(
        @StringForgery fakeScope: String,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        val fakeRegions = listOf(Rect(0, 0, 5, 5), Rect(10, 10, 20, 20))
        stubResolution(fakeResourceId)

        // When
        val processed = process(
            fixture,
            textDetector { _, onComplete -> onComplete(TextDetectionOutcome.Detected(fakeRegions)) }
        )

        // Then
        assertResolved(processed.snapshot, fakeResourceId)
        verify(mockCanvasWrapper).createCanvas(fixture.bitmap)
        val inOrder = inOrder(mockCanvas, mockResourceResolver)
        fakeRegions.forEach { inOrder.verify(mockCanvas).drawRect(eq(it), any<Paint>()) }
        inOrder.verify(mockResourceResolver).resolveResourceIdFromBitmap(eq(fixture.bitmap), any())
    }

    @Test
    fun `M resolve the pixel resource without painting W process { no text detected }`(
        @StringForgery fakeScope: String,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        stubResolution(fakeResourceId)

        // When
        val processed = process(
            fixture,
            textDetector { _, onComplete -> onComplete(TextDetectionOutcome.Detected(emptyList())) }
        )

        // Then
        assertResolved(processed.snapshot, fakeResourceId)
        verifyNoInteractions(mockCanvasWrapper)
    }

    @Test
    fun `M downgrade to a placeholder W process { resource resolution fails }`(@StringForgery fakeScope: String) {
        // Given
        val fixture = Fixture(fakeScope)
        stubResolution(resourceId = null)

        // When
        val processed = process(
            fixture,
            textDetector { _, onComplete -> onComplete(TextDetectionOutcome.Detected(emptyList())) }
        )

        // Then
        assertThat(processed.snapshot.wireframes.single())
            .isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
    }

    @Test
    fun `M downgrade to a placeholder and never upload W process { regions cannot be painted }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockCanvasWrapper.createCanvas(any())).thenReturn(null)

        // When
        val processed = process(fixture, detectedRegion())

        // Then
        assertPlaceholderWithoutUpload(processed.snapshot)
    }

    @Test
    fun `M downgrade to a placeholder and never upload W process { painting a region throws }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        doThrow(IllegalStateException()).whenever(mockCanvas).drawRect(any<Rect>(), any<Paint>())

        // When
        val processed = process(fixture, detectedRegion())

        // Then
        assertPlaceholderWithoutUpload(processed.snapshot)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            PixelFallbackSnapshotProcessor.MASKING_FAILED_MESSAGE,
            IllegalStateException::class.java,
            onlyOnce = true
        )
    }

    @Test
    fun `M downgrade to a placeholder and never upload W process { reported regions cannot be read }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        val fakeRegions: List<Rect> = mock()
        whenever(fakeRegions.isEmpty()).thenThrow(IllegalStateException())

        // When
        val processed = process(
            fixture,
            textDetector { _, onComplete -> onComplete(TextDetectionOutcome.Detected(fakeRegions)) }
        )

        // Then
        assertPlaceholderWithoutUpload(processed.snapshot)
    }

    @Test
    fun `M downgrade to a placeholder W process { detector throws }`(@StringForgery fakeScope: String) {
        // Given
        val fixture = Fixture(fakeScope)

        // When
        val processed = process(fixture, textDetector { _, _ -> throw IllegalArgumentException() })

        // Then
        assertPlaceholderWithoutUpload(processed.snapshot)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            PixelFallbackSnapshotProcessor.DETECTION_FAILED_MESSAGE,
            IllegalArgumentException::class.java,
            onlyOnce = true
        )
    }

    @Test
    fun `M downgrade to a placeholder W process { detector fails to link }`(@StringForgery fakeScope: String) {
        // Given
        val fixture = Fixture(fakeScope)

        // When
        val processed = process(fixture, textDetector { _, _ -> throw NoClassDefFoundError() })

        // Then
        assertPlaceholderWithoutUpload(processed.snapshot)
    }

    @Test
    fun `M downgrade to a placeholder W process { detector fails an assertion }`(@StringForgery fakeScope: String) {
        // Given
        val fixture = Fixture(fakeScope)

        // When
        val processed = process(fixture, textDetector { _, _ -> throw AssertionError() })

        // Then
        assertPlaceholderWithoutUpload(processed.snapshot)
    }

    @Test
    fun `M keep the first result W process { detector completes twice }`(
        @StringForgery fakeScope: String,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        stubResolution(fakeResourceId)

        // When
        val processed = process(
            fixture,
            textDetector { _, onComplete ->
                onComplete(TextDetectionOutcome.Detected(emptyList()))
                onComplete(TextDetectionOutcome.Unavailable)
                onComplete(TextDetectionOutcome.Detected(emptyList()))
            }
        )

        // Then
        assertResolved(processed.snapshot, fakeResourceId)
        verify(mockResourceResolver).resolveResourceIdFromBitmap(any(), any())
    }

    @Test
    fun `M wait for the other captures W process { resolver reports twice for one capture }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        doAnswer { invocation ->
            val callback = invocation.getArgument<ResourceResolverCallback>(1)
            callback.onSuccess("first")
            callback.onFailure()
            null
        }.whenever(mockResourceResolver).resolveResourceIdFromBitmap(any(), any())
        var otherOnComplete: ((TextDetectionOutcome) -> Unit)? = null

        // When
        val processed = process(
            fixture,
            textDetector { bitmap, onComplete ->
                if (bitmap === fixture.otherBitmap) {
                    otherOnComplete = onComplete
                } else {
                    onComplete(TextDetectionOutcome.Detected(emptyList()))
                }
            },
            captures = listOf(
                fixture.pending,
                PendingPixelCapture(fixture.otherPixel, fixture.otherOwner, fixture.otherBitmap)
            ),
            snapshot = fixture.twoPixelSnapshot
        )

        // Then
        assertThat(processed.results).isEmpty()
        otherOnComplete?.invoke(TextDetectionOutcome.Unavailable)
        assertThat(processed.results).hasSize(1)
    }

    @Test
    fun `M arm the timeout before calling the detector W process { detector blocks }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        var scheduledWhenCalled = 0

        // When
        process(fixture, textDetector { _, _ -> scheduledWhenCalled = fakeScheduler.scheduled.size })

        // Then
        assertThat(scheduledWhenCalled).isEqualTo(1)
    }

    @Test
    fun `M keep the encoding W process { detector throws after completing, resolver is asynchronous }`(
        @StringForgery fakeScope: String,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        var capturedCallback: ResourceResolverCallback? = null
        doAnswer { invocation ->
            capturedCallback = invocation.getArgument<ResourceResolverCallback>(1)
            null
        }.whenever(mockResourceResolver).resolveResourceIdFromBitmap(any(), any())
        val processed = process(
            fixture,
            textDetector { _, onComplete ->
                onComplete(TextDetectionOutcome.Detected(emptyList()))
                error("fake detector failure")
            }
        )

        // When
        capturedCallback?.onSuccess(fakeResourceId)

        // Then
        assertResolved(processed.snapshot, fakeResourceId)
    }

    @Test
    fun `M downgrade to a placeholder W process { the timeout passes before a capture starts }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        var detectionsStarted = 0

        // When
        val processed = process(
            fixture,
            textDetector { _, _ ->
                detectionsStarted++
                fakeScheduler.scheduled.single().second()
            },
            captures = listOf(
                fixture.pending,
                PendingPixelCapture(fixture.otherPixel, fixture.otherOwner, fixture.otherBitmap)
            ),
            snapshot = fixture.twoPixelSnapshot
        )

        // Then
        assertThat(detectionsStarted).isEqualTo(1)
        assertThat(processed.snapshot.wireframes).hasSize(2)
        assertThat(processed.snapshot.wireframes).allMatch { it is CapturedWireframe.PrivacyPlaceholder }
        verify(mockResourceResolver, never()).resolveResourceIdFromBitmap(any(), any())
    }

    @Test
    fun `M complete the snapshot W process { the timeout passes while the detector call blocks }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        val results = mutableListOf<SnapshotProcessingResult>()
        var resultsWhileBlocked = -1

        // When
        process(
            fixture,
            textDetector { _, _ ->
                fakeScheduler.scheduled.single().second()
                resultsWhileBlocked = results.size
            },
            captures = listOf(
                fixture.pending,
                PendingPixelCapture(fixture.otherPixel, fixture.otherOwner, fixture.otherBitmap)
            ),
            snapshot = fixture.twoPixelSnapshot,
            results = results
        )

        // Then
        assertThat(resultsWhileBlocked).isEqualTo(1)
    }

    @Test
    fun `M keep the encoding W process { the timeout passes before a capture that skips detection starts }`(
        @StringForgery fakeScope: String,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        stubResolution(fakeResourceId)

        // When
        val processed = process(
            fixture,
            textDetector { _, _ -> fakeScheduler.scheduled.single().second() },
            captures = listOf(
                fixture.pending,
                PendingPixelCapture(
                    fixture.otherPixel,
                    fixture.otherOwner,
                    fixture.otherBitmap,
                    skipsTextDetection = true
                )
            ),
            snapshot = fixture.twoPixelSnapshot
        )

        // Then
        val wireframes = processed.snapshot.wireframes
        assertThat(wireframes.filterIsInstance<CapturedWireframe.Pixel>().single().resource)
            .isEqualTo(PixelResource.Resolved(fakeResourceId, "image/webp"))
        assertThat(wireframes.filterIsInstance<CapturedWireframe.PrivacyPlaceholder>()).hasSize(1)
    }

    @Test
    fun `M ignore the second result W process { detector completes twice while the first is encoding }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)

        // When
        process(
            fixture,
            textDetector { _, onComplete ->
                onComplete(TextDetectionOutcome.Detected(emptyList()))
                onComplete(TextDetectionOutcome.Detected(emptyList()))
            }
        )

        // Then
        verify(mockResourceResolver).resolveResourceIdFromBitmap(any(), any())
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            PixelFallbackSnapshotProcessor.IGNORED_DETECTION_MESSAGE,
            onlyOnce = true
        )
    }

    @Test
    fun `M keep half of the time left W process { the generation has no practical deadline }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)

        // When
        process(fixture, textDetector { _, _ -> }, deadlineNs = Long.MAX_VALUE)

        // Then
        assertThat(fakeScheduler.scheduled.single().first)
            .isEqualTo(Long.MAX_VALUE / 100 * PixelFallbackSnapshotProcessor.DETECTION_BUDGET_PERCENT)
    }

    @Test
    fun `M not arm the timeout W process { every capture skips text detection }`(
        @StringForgery fakeScope: String,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        stubResolution(fakeResourceId)

        // When
        process(fixture, textDetector { _, _ -> }, captures = listOf(fixture.pendingSkippingDetection))

        // Then
        assertThat(fakeScheduler.scheduled).isEmpty()
    }

    @Test
    fun `M not arm the timeout W process { the generation is already over }`(@StringForgery fakeScope: String) {
        // Given
        val fixture = Fixture(fakeScope)
        fakeNowNs = FAKE_DEADLINE_NS + 1

        // When
        process(fixture, textDetector { _, _ -> })

        // Then
        assertThat(fakeScheduler.scheduled).isEmpty()
    }

    @Test
    fun `M keep the encoding W process { the timeout passes while a capture is encoding }`(
        @StringForgery fakeScope: String,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        var resolverCallback: ResourceResolverCallback? = null
        doAnswer { invocation ->
            resolverCallback = invocation.getArgument<ResourceResolverCallback>(1)
            null
        }.whenever(mockResourceResolver).resolveResourceIdFromBitmap(any(), any())
        val processed = process(
            fixture,
            textDetector { bitmap, onComplete ->
                if (bitmap === fixture.bitmap) onComplete(TextDetectionOutcome.Detected(emptyList()))
            },
            captures = listOf(
                fixture.pending,
                PendingPixelCapture(fixture.otherPixel, fixture.otherOwner, fixture.otherBitmap)
            ),
            snapshot = fixture.twoPixelSnapshot
        )

        // When
        fakeScheduler.scheduled.single().second()
        checkNotNull(resolverCallback).onSuccess(fakeResourceId)

        // Then
        val wireframes = processed.snapshot.wireframes
        assertThat(wireframes.filterIsInstance<CapturedWireframe.Pixel>().single().resource)
            .isEqualTo(PixelResource.Resolved(fakeResourceId, "image/webp"))
        assertThat(wireframes.filterIsInstance<CapturedWireframe.PrivacyPlaceholder>()).hasSize(1)
    }

    @Test
    fun `M leave the timeout to expire W process { detection completes before process returns }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        val processed = process(
            fixture,
            textDetector { _, onComplete -> onComplete(TextDetectionOutcome.Unavailable) }
        )

        // When
        fakeScheduler.scheduled.single().second()

        // Then
        assertThat(fakeScheduler.cancelCount).isEqualTo(0)
        assertThat(processed.results).hasSize(1)
    }

    @Test
    fun `M downgrade to a placeholder and ignore the late result W process { detector misses its deadline }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        var capturedOnComplete: ((TextDetectionOutcome) -> Unit)? = null
        fakeNowNs = FAKE_NOW_NS
        val processed = process(fixture, textDetector { _, onComplete -> capturedOnComplete = onComplete })
        assertThat(processed.results).isEmpty()

        // When
        val (delayNs, timeoutTask) = fakeScheduler.scheduled.single()
        timeoutTask()
        checkNotNull(capturedOnComplete).invoke(TextDetectionOutcome.Detected(listOf(Rect(0, 0, 5, 5))))

        // Then
        assertThat(delayNs).isEqualTo(
            (FAKE_DEADLINE_NS - FAKE_NOW_NS) * PixelFallbackSnapshotProcessor.DETECTION_BUDGET_PERCENT / 100
        )
        assertPlaceholderWithoutUpload(processed.snapshot)
        verifyNoInteractions(mockCanvasWrapper)
    }

    @Test
    fun `M request detection cancellation W process {capture times out}`(@StringForgery fakeScope: String) {
        // Given
        val fixture = Fixture(fakeScope)
        lateinit var callback: CancellationAwareCallback<*>
        val detector = textDetector { _, onComplete -> callback = onComplete as CancellationAwareCallback<*> }
        val processed = process(fixture, detector)
        val cancelledBeforeTimeout = callback.shouldStop()

        // When
        fakeScheduler.scheduled.single().second()

        // Then
        assertThat(cancelledBeforeTimeout).isFalse()
        assertThat(callback.shouldStop()).isTrue()
        assertPlaceholderWithoutUpload(processed.snapshot)
    }

    @Test
    fun `M leave the timeout to expire W cancel returned work`(@StringForgery fakeScope: String) {
        // Given
        val fixture = Fixture(fakeScope)
        val processed = process(fixture, textDetector { _, _ -> })

        // When
        processed.work.cancel()

        // Then
        assertThat(fakeScheduler.cancelCount).isEqualTo(0)
    }

    @Test
    fun `M neither paint nor encode W process { generation is over before the detector completes }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        var capturedOnComplete: ((TextDetectionOutcome) -> Unit)? = null
        process(fixture, textDetector { _, onComplete -> capturedOnComplete = onComplete })

        // When
        fakeNowNs = FAKE_DEADLINE_NS + 1
        checkNotNull(capturedOnComplete).invoke(TextDetectionOutcome.Detected(listOf(Rect(0, 0, 5, 5))))

        // Then
        verifyNoInteractions(mockCanvasWrapper)
        verify(mockResourceResolver, never()).resolveResourceIdFromBitmap(any(), any())
    }

    @Test
    fun `M not encode W process { generation is over before a capture with no detection starts }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)

        // When
        process(
            fixture,
            textDetector { _, _ -> fakeNowNs = FAKE_DEADLINE_NS + 1 },
            captures = listOf(
                fixture.pending,
                PendingPixelCapture(
                    fixture.otherPixel,
                    fixture.otherOwner,
                    fixture.otherBitmap,
                    skipsTextDetection = true
                )
            ),
            snapshot = fixture.twoPixelSnapshot
        )

        // Then
        verifyNoInteractions(mockResourceResolver)
    }

    private class ComposeTextFallbackScene(
        forge: Forge,
        text: String,
        modifiers: List<CapturedModifier> = emptyList()
    ) {
        private val scope = forge.anAlphabeticalString()
        val fixture = Fixture(scope)
        private val hostIdentity = fixture.identityFactory.view(
            fixture.identityFactory.window(forge.anAlphabeticalString()),
            forge.anAlphabeticalString()
        )
        val composeOwnerIdentity = fixture.identityFactory.composeNode(hostIdentity, forge.anAlphabeticalString())
        private val pixelIdentity = fixture.identityFactory.imageWireframe(composeOwnerIdentity)
        val fallbackIdentity = fixture.identityFactory.composeNode(composeOwnerIdentity, forge.anAlphabeticalString())
        private val bounds = CapturedBounds(
            x = forge.aLong(min = 0L, max = 100L),
            y = forge.aLong(min = 0L, max = 100L),
            width = forge.aLong(min = 10L, max = 200L),
            height = forge.aLong(min = 10L, max = 200L)
        )
        private val pixelWireframe = CapturedWireframe.Pixel(
            identity = pixelIdentity,
            bounds = bounds,
            resource = PixelResource.Unresolved
        )
        val textWireframe = CapturedWireframe.Text(
            identity = fixture.identityFactory.textWireframe(fallbackIdentity),
            bounds = bounds,
            text = text,
            textStyle = CapturedTextStyle(
                family = forge.anAlphabeticalString(),
                size = forge.aLong(min = 8L, max = 32L),
                color = "#${forge.aStringMatching("[0-9A-F]{8}")}"
            )
        )
        private val fallbackLayer = CapturedLayer(
            identity = fallbackIdentity,
            kind = CapturedLayerKind.COMPOSE_NODE,
            bounds = bounds,
            children = listOf(CapturedChild.Wireframe(textWireframe.identity))
        )
        private val composeOwnerLayer = CapturedLayer(
            identity = composeOwnerIdentity,
            kind = CapturedLayerKind.COMPOSE_NODE,
            bounds = bounds,
            children = listOf(
                CapturedChild.Wireframe(pixelIdentity),
                CapturedChild.Layer(fallbackIdentity)
            ),
            modifiers = modifiers
        )
        private val root = CapturedLayer(
            identity = fixture.identityFactory.screenRoot(),
            kind = CapturedLayerKind.SYNTHETIC_SCREEN_ROOT,
            bounds = bounds,
            children = listOf(CapturedChild.Layer(composeOwnerIdentity))
        )
        val snapshot = CapturedFullSnapshot(
            timestamp = forge.aPositiveLong(),
            scope = RumViewIdentityScope(scope),
            root = root,
            layers = listOf(fallbackLayer, composeOwnerLayer),
            wireframes = listOf(pixelWireframe, textWireframe),
            viewportSize = CapturedViewportSize(bounds.width, bounds.height)
        )
        val pending = PendingPixelCapture(pixelIdentity, composeOwnerIdentity, fixture.bitmap)
    }

    private class Processed(val work: CancellableCaptureWork, val results: List<SnapshotProcessingResult>) {
        val snapshot: CapturedFullSnapshot get() = (results.single() as SnapshotProcessingResult.Completed).snapshot
    }

    private class FakeCaptureTaskScheduler : CaptureTaskScheduler {
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        var cancelCount = 0

        override fun schedule(delayNs: Long, task: () -> Unit): CancellableCaptureWork {
            scheduled += delayNs to task
            return CancellableCaptureWork { cancelCount++ }
        }
    }

    private fun process(
        fixture: Fixture,
        textDetector: TextDetector?,
        captures: List<PendingPixelCapture> = listOf(fixture.pending),
        snapshot: CapturedFullSnapshot = fixture.snapshot,
        deadlineNs: Long = FAKE_DEADLINE_NS,
        results: MutableList<SnapshotProcessingResult> = mutableListOf()
    ): Processed {
        val testedProcessor = PixelFallbackSnapshotProcessor(
            resourceResolver = mockResourceResolver,
            textDetector = textDetector,
            internalLogger = mockInternalLogger,
            detectionTimeoutScheduler = fakeScheduler,
            canvasWrapper = mockCanvasWrapper
        )
        val work = testedProcessor.process(
            SnapshotProcessingRequest(generationContext(deadlineNs), snapshot, captures, fixture.identityFactory),
            SnapshotProcessingCallback { results += it }
        )
        return Processed(work, results)
    }

    private fun textDetector(
        detect: (Bitmap, (TextDetectionOutcome) -> Unit) -> Unit
    ): TextDetector = object : TextDetector {
        override fun detectTextRegions(bitmap: Bitmap, onComplete: (TextDetectionOutcome) -> Unit) {
            detect(bitmap, onComplete)
        }
    }

    private fun detectedRegion() = textDetector { _, onComplete ->
        onComplete(TextDetectionOutcome.Detected(listOf(Rect(0, 0, 5, 5))))
    }

    private fun stubResolution(resourceId: String?) {
        doAnswer { invocation ->
            val callback = invocation.getArgument<ResourceResolverCallback>(1)
            if (resourceId != null) callback.onSuccess(resourceId) else callback.onFailure()
            null
        }.whenever(mockResourceResolver).resolveResourceIdFromBitmap(any(), any())
    }

    private fun assertResolved(snapshot: CapturedFullSnapshot, resourceId: String) {
        val pixel = snapshot.wireframes.single() as CapturedWireframe.Pixel
        assertThat(pixel.resource).isEqualTo(PixelResource.Resolved(resourceId, "image/webp"))
    }

    private fun assertPlaceholderWithoutUpload(snapshot: CapturedFullSnapshot) {
        assertThat(snapshot.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        verify(mockResourceResolver, never()).resolveResourceIdFromBitmap(any(), any())
    }

    private companion object {
        const val FAKE_DEADLINE_NS = 1_000_000_000L
        const val FAKE_NOW_NS = 400_000_000L
    }
}
