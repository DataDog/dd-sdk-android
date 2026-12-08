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
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.internal.utils.CancellationAwareCallback
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.recorder.resources.BitmapSignatureGenerator
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceResolver
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceResolverCallback
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import com.datadog.android.sessionreplay.recorder.privacy.TextDetector
import com.datadog.android.sessionreplay.recorder.wrappers.CanvasWrapper
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.lang.ref.WeakReference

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
    private val mockRecaptureTrigger: RecaptureTrigger = mock()
    private val mockSignatureGenerator: BitmapSignatureGenerator = mock()
    private val mockDetectionAdmission: DetectionAdmission = mock()
    private val fakeScheduler = FakeCaptureTaskScheduler()
    private var fakeNowNs = 0L

    @BeforeEach
    fun setUp() {
        whenever(mockCanvasWrapper.createCanvas(any())).thenReturn(mockCanvas)
        whenever(mockSignatureGenerator.generateSignature(any())).thenReturn(null)
        whenever(mockDetectionAdmission.admits(any())) doReturn true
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
    fun `M downgrade to a placeholder and still detect W process { the timeout passes before a capture starts }`(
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
        assertThat(detectionsStarted).isEqualTo(2)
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
    fun `M downgrade to a placeholder W process { detector misses its deadline }`(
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
    }

    @Test
    fun `M remember the late result W process { detector misses its deadline }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        val fakeRegion = Rect(0, 0, 5, 5)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        stubResolution(fakeResourceId)
        val detector = SwitchableDetector()
        val testedProcessor = createProcessor(detector)
        val first = processLate(fixture, detector, testedProcessor, TextDetectionOutcome.Detected(listOf(fakeRegion)))
        var detections = 0
        detector.delegate = textDetector { _, _ -> detections++ }

        // When
        val next = process(fixture, detector, testedProcessor = testedProcessor)

        // Then
        assertThat(first.snapshot.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        val inOrder = inOrder(mockCanvas, mockResourceResolver)
        inOrder.verify(mockCanvas).drawRect(eq(fakeRegion), any<Paint>())
        inOrder.verify(mockResourceResolver).resolveResourceIdFromBitmap(eq(fixture.bitmap), any())
        assertResolved(next.snapshot, fakeResourceId)
        assertThat(detections).isEqualTo(0)
    }

    @Test
    fun `M remember the late result once W process { detector reports twice after its deadline }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        stubResolution(fakeResourceId)
        var capturedOnComplete: ((TextDetectionOutcome) -> Unit)? = null
        process(fixture, textDetector { _, onComplete -> capturedOnComplete = onComplete })
        fakeScheduler.scheduled.single().second()

        // When
        checkNotNull(capturedOnComplete).invoke(TextDetectionOutcome.Detected(emptyList()))
        checkNotNull(capturedOnComplete).invoke(TextDetectionOutcome.Detected(emptyList()))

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
    fun `M not keep the snapshot reachable W process { the detection goes on after the timeout }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        var runningDetection: ((TextDetectionOutcome) -> Unit)? = null
        val testedProcessor = createProcessor(textDetector { _, onComplete -> runningDetection = onComplete })
        val callbackOwner = processWithCallbackOwner(fixture, testedProcessor)

        // When
        fakeScheduler.scheduled.last().second()
        repeat(GC_ROUNDS) { System.gc() }

        // Then
        assertThat(runningDetection).isNotNull()
        assertThat(callbackOwner.get()).isNull()
    }

    @Test
    fun `M take the remembered resource without detecting W process { the same pixels resolved before }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        stubResolution(fakeResourceId)
        var detections = 0
        val detector = textDetector { _, onComplete ->
            detections++
            onComplete(TextDetectionOutcome.Detected(listOf(Rect(0, 0, 5, 5))))
        }
        val testedProcessor = createProcessor(detector)
        process(fixture, detector, testedProcessor = testedProcessor)

        // When
        val processed = process(fixture, detector, testedProcessor = testedProcessor)

        // Then
        assertResolved(processed.snapshot, fakeResourceId)
        assertThat(detections).isEqualTo(1)
        verify(mockCanvasWrapper).createCanvas(fixture.bitmap)
        verify(mockResourceResolver).resolveResourceIdFromBitmap(any(), any())
    }

    @Test
    fun `M detect again W process { the earlier detection reported Unavailable }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        var detections = 0
        val detector = textDetector { _, onComplete ->
            detections++
            onComplete(TextDetectionOutcome.Unavailable)
        }
        val testedProcessor = createProcessor(detector)
        process(fixture, detector, testedProcessor = testedProcessor)

        // When
        process(fixture, detector, testedProcessor = testedProcessor)

        // Then
        assertThat(detections).isEqualTo(2)
    }

    @Test
    fun `M keep the placeholder without detecting W process { the same pixels were unverifiable }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        var detections = 0
        val detector = textDetector { _, onComplete ->
            detections++
            onComplete(TextDetectionOutcome.Unverifiable())
        }
        val testedProcessor = createProcessor(detector)
        process(fixture, detector, testedProcessor = testedProcessor)

        // When
        val processed = process(fixture, detector, testedProcessor = testedProcessor)

        // Then
        assertPlaceholderWithoutUpload(processed.snapshot)
        assertThat(detections).isEqualTo(1)
        verify(mockDetectionAdmission).admits(fakeSignature)
    }

    @Test
    fun `M keep the placeholder without detecting W process { a late result was unverifiable }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        val detector = SwitchableDetector()
        val testedProcessor = createProcessor(detector)
        processLate(fixture, detector, testedProcessor, TextDetectionOutcome.Unverifiable())
        var detections = 0
        detector.delegate = textDetector { _, _ -> detections++ }

        // When
        val processed = process(fixture, detector, testedProcessor = testedProcessor)

        // Then
        assertPlaceholderWithoutUpload(processed.snapshot)
        assertThat(detections).isEqualTo(0)
    }

    @Test
    fun `M request a recapture W process { a late result is unverifiable }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        val detector = SwitchableDetector()

        // When
        processLate(fixture, detector, createProcessor(detector), TextDetectionOutcome.Unverifiable())

        // Then
        verify(mockRecaptureTrigger).requestRecapture()
    }

    @Test
    fun `M keep the placeholder without signing or detecting W process { the detector cannot take the size }`(
        @StringForgery fakeScope: String,
        @IntForgery(min = 1, max = 4_000) fakeWidth: Int,
        @IntForgery(min = 1, max = 4_000) fakeHeight: Int
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(fixture.bitmap.width) doReturn fakeWidth
        whenever(fixture.bitmap.height) doReturn fakeHeight
        val detector = SizeCheckingDetector { _, _ -> false }

        // When
        val processed = process(fixture, detector)

        // Then
        assertPlaceholderWithoutUpload(processed.snapshot)
        assertThat(detector.sizesAsked).containsExactly(fakeWidth to fakeHeight)
        assertThat(detector.detections).isEqualTo(0)
        verifyNoInteractions(mockSignatureGenerator)
        verify(mockDetectionAdmission, never()).admits(any())
    }

    @Test
    fun `M downgrade to a placeholder W process { the size check throws }`(@StringForgery fakeScope: String) {
        // Given
        val fixture = Fixture(fakeScope)
        val detector = SizeCheckingDetector { _, _ -> throw IllegalStateException() }

        // When
        val processed = process(fixture, detector)

        // Then
        assertPlaceholderWithoutUpload(processed.snapshot)
        assertThat(detector.detections).isEqualTo(0)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            PixelFallbackSnapshotProcessor.DETECTION_FAILED_MESSAGE,
            IllegalStateException::class.java,
            onlyOnce = true
        )
    }

    @Test
    fun `M detect again W process { the pixels differ }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        whenever(mockSignatureGenerator.generateSignature(fixture.otherBitmap)) doReturn fakeSignature + 1
        stubResolution(fakeResourceId)
        var detections = 0
        val detector = textDetector { _, onComplete ->
            detections++
            onComplete(TextDetectionOutcome.Detected(emptyList()))
        }
        val testedProcessor = createProcessor(detector)
        process(fixture, detector, testedProcessor = testedProcessor)

        // When
        process(
            fixture,
            detector,
            captures = listOf(PendingPixelCapture(fixture.otherPixel, fixture.otherOwner, fixture.otherBitmap)),
            snapshot = fixture.twoPixelSnapshot,
            testedProcessor = testedProcessor
        )

        // Then
        assertThat(detections).isEqualTo(2)
    }

    @Test
    fun `M detect every time W process { the pixels have no signature }`(@StringForgery fakeScope: String) {
        // Given
        val fixture = Fixture(fakeScope)
        stubResolution("fake-resource")
        var detections = 0
        val detector = textDetector { _, onComplete ->
            detections++
            onComplete(TextDetectionOutcome.Detected(emptyList()))
        }
        val testedProcessor = createProcessor(detector)
        process(fixture, detector, testedProcessor = testedProcessor)

        // When
        process(fixture, detector, testedProcessor = testedProcessor)

        // Then
        assertThat(detections).isEqualTo(2)
    }

    @Test
    fun `M detect again W process { the regions could not be painted before }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        whenever(mockCanvasWrapper.createCanvas(any())).thenReturn(null)
        var detections = 0
        val detector = textDetector { _, onComplete ->
            detections++
            onComplete(TextDetectionOutcome.Detected(listOf(Rect(0, 0, 5, 5))))
        }
        val testedProcessor = createProcessor(detector)
        process(fixture, detector, testedProcessor = testedProcessor)

        // When
        process(fixture, detector, testedProcessor = testedProcessor)

        // Then
        assertThat(detections).isEqualTo(2)
    }

    @Test
    fun `M detect again W process { the resource could not be resolved before }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        stubResolution(resourceId = null)
        var detections = 0
        val detector = textDetector { _, onComplete ->
            detections++
            onComplete(TextDetectionOutcome.Detected(emptyList()))
        }
        val testedProcessor = createProcessor(detector)
        process(fixture, detector, testedProcessor = testedProcessor)

        // When
        process(fixture, detector, testedProcessor = testedProcessor)

        // Then
        assertThat(detections).isEqualTo(2)
    }

    @Test
    fun `M request a recapture W process { a late result is remembered }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        stubResolution(fakeResourceId)
        val detector = SwitchableDetector()

        // When
        processLate(fixture, detector, createProcessor(detector), TextDetectionOutcome.Detected(emptyList()))

        // Then
        verify(mockRecaptureTrigger).requestRecapture()
    }

    @Test
    fun `M request a recapture without encoding W process { a late result is Unavailable }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        val detector = SwitchableDetector()

        // When
        processLate(fixture, detector, createProcessor(detector), TextDetectionOutcome.Unavailable)

        // Then
        verify(mockRecaptureTrigger).requestRecapture()
        verifyNoInteractions(mockResourceResolver)
    }

    @Test
    fun `M not request a recapture W process { the detector reports Unavailable before it returns }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature

        // When
        process(fixture, textDetector { _, onComplete -> onComplete(TextDetectionOutcome.Unavailable) })

        // Then
        verifyNoInteractions(mockRecaptureTrigger)
    }

    @Test
    fun `M not request a recapture W process { a recognition ends Unavailable, no placeholders remain }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        stubResolution(fakeResourceId)
        var capturedOnComplete: ((TextDetectionOutcome) -> Unit)? = null
        val detector = SwitchableDetector()
        detector.delegate = textDetector { _, onComplete -> capturedOnComplete = onComplete }
        val testedProcessor = createProcessor(detector)
        process(fixture, detector, testedProcessor = testedProcessor)
        fakeScheduler.scheduled.last().second()
        process(
            fixture,
            detector,
            captures = listOf(fixture.pendingSkippingDetection),
            testedProcessor = testedProcessor
        )

        // When
        checkNotNull(capturedOnComplete).invoke(TextDetectionOutcome.Unavailable)

        // Then
        verifyNoInteractions(mockRecaptureTrigger)
    }

    @Test
    fun `M not request a recapture W process { a late result cannot be encoded }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        stubResolution(resourceId = null)
        val detector = SwitchableDetector()

        // When
        processLate(fixture, detector, createProcessor(detector), TextDetectionOutcome.Detected(emptyList()))

        // Then
        verifyNoInteractions(mockRecaptureTrigger)
    }

    @Test
    fun `M not encode W process { a late result has no regions that can be painted }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        whenever(mockCanvasWrapper.createCanvas(any())).thenReturn(null)
        val detector = SwitchableDetector()

        // When
        processLate(
            fixture,
            detector,
            createProcessor(detector),
            TextDetectionOutcome.Detected(listOf(Rect(0, 0, 5, 5)))
        )

        // Then
        verifyNoInteractions(mockResourceResolver)
        verifyNoInteractions(mockRecaptureTrigger)
    }

    @Test
    fun `M request one recapture W process { several late results are remembered }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        whenever(mockSignatureGenerator.generateSignature(fixture.otherBitmap)) doReturn fakeSignature + 1
        stubResolution(fakeResourceId)
        val onCompletes = mutableListOf<(TextDetectionOutcome) -> Unit>()
        process(
            fixture,
            textDetector { _, onComplete -> onCompletes += onComplete },
            captures = listOf(
                fixture.pending,
                PendingPixelCapture(fixture.otherPixel, fixture.otherOwner, fixture.otherBitmap)
            ),
            snapshot = fixture.twoPixelSnapshot
        )
        fakeScheduler.scheduled.single().second()

        // When
        onCompletes.forEach { it(TextDetectionOutcome.Detected(emptyList())) }

        // Then
        verify(mockRecaptureTrigger).requestRecapture()
    }

    @Test
    fun `M request another recapture W process { a snapshot resolved entirely in between }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        val laterBitmap: Bitmap = mock()
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        whenever(mockSignatureGenerator.generateSignature(laterBitmap)) doReturn fakeSignature + 1
        stubResolution(fakeResourceId)
        val detector = SwitchableDetector()
        val testedProcessor = createProcessor(detector)
        processLate(fixture, detector, testedProcessor, TextDetectionOutcome.Detected(emptyList()))
        process(fixture, detector, testedProcessor = testedProcessor)

        // When
        processLate(fixture, detector, testedProcessor, TextDetectionOutcome.Detected(emptyList()), laterBitmap)

        // Then
        verify(mockRecaptureTrigger, times(2)).requestRecapture()
    }

    @RepeatedTest(8)
    fun `M not request another recapture W process { a snapshot in between still has a failed capture }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String,
        @Forgery fakeFailure: PixelFailure
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        val laterBitmap: Bitmap = mock()
        val unsignedBitmap: Bitmap = mock()
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        whenever(mockSignatureGenerator.generateSignature(laterBitmap)) doReturn fakeSignature + 1
        stubResolution(fakeResourceId)
        val detector = SwitchableDetector()
        val testedProcessor = createProcessor(detector)
        processLate(fixture, detector, testedProcessor, TextDetectionOutcome.Detected(emptyList()))
        detector.delegate = textDetector { _, onComplete -> onComplete(TextDetectionOutcome.Unavailable) }
        process(
            fixture,
            detector,
            captures = listOf(
                PendingPixelCapture(
                    fixture.pixelIdentity,
                    fixture.ownerIdentity,
                    unsignedBitmap,
                    failure = fakeFailure
                )
            ),
            testedProcessor = testedProcessor
        )

        // When
        processLate(fixture, detector, testedProcessor, TextDetectionOutcome.Detected(emptyList()), laterBitmap)

        // Then
        verify(mockRecaptureTrigger).requestRecapture()
    }

    @Test
    fun `M request another recapture W process { a snapshot without pixel captures in between }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        val laterBitmap: Bitmap = mock()
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        whenever(mockSignatureGenerator.generateSignature(laterBitmap)) doReturn fakeSignature + 1
        stubResolution(fakeResourceId)
        val detector = SwitchableDetector()
        val testedProcessor = createProcessor(detector)
        processLate(fixture, detector, testedProcessor, TextDetectionOutcome.Detected(emptyList()))
        process(fixture, detector, captures = emptyList(), testedProcessor = testedProcessor)

        // When
        processLate(fixture, detector, testedProcessor, TextDetectionOutcome.Detected(emptyList()), laterBitmap)

        // Then
        verify(mockRecaptureTrigger, times(2)).requestRecapture()
    }

    @Test
    fun `M not request another recapture W process { the generation expired in between }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        val laterBitmap: Bitmap = mock()
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        whenever(mockSignatureGenerator.generateSignature(laterBitmap)) doReturn fakeSignature + 1
        stubResolution(fakeResourceId)
        val detector = SwitchableDetector()
        val testedProcessor = createProcessor(detector)
        processLate(fixture, detector, testedProcessor, TextDetectionOutcome.Detected(emptyList()))
        fakeNowNs = FAKE_DEADLINE_NS + 1
        process(fixture, detector, testedProcessor = testedProcessor)
        fakeNowNs = 0L

        // When
        processLate(fixture, detector, testedProcessor, TextDetectionOutcome.Detected(emptyList()), laterBitmap)

        // Then
        verify(mockRecaptureTrigger).requestRecapture()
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
    fun `M remember the result without using it W process { generation is over before the detector completes }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        stubResolution(fakeResourceId)
        var capturedOnComplete: ((TextDetectionOutcome) -> Unit)? = null
        val processed = process(fixture, textDetector { _, onComplete -> capturedOnComplete = onComplete })

        // When
        fakeNowNs = FAKE_DEADLINE_NS + 1
        checkNotNull(capturedOnComplete).invoke(TextDetectionOutcome.Detected(listOf(Rect(0, 0, 5, 5))))

        // Then
        verify(mockCanvasWrapper).createCanvas(fixture.bitmap)
        verify(mockResourceResolver).resolveResourceIdFromBitmap(eq(fixture.bitmap), any())
        verify(mockRecaptureTrigger).requestRecapture()
        val pixel = processed.snapshot.wireframes.single() as CapturedWireframe.Pixel
        assertThat(pixel.resource).isEqualTo(PixelResource.Unresolved)
    }

    @Test
    fun `M neither paint nor encode W process { generation is over before the detector completes, no signature }`(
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

    @Test
    fun `M detect once and resolve both W process { two captures have the same pixels }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        whenever(mockSignatureGenerator.generateSignature(fixture.otherBitmap)) doReturn fakeSignature
        stubResolution(fakeResourceId)
        val onCompletes = mutableListOf<(TextDetectionOutcome) -> Unit>()
        val processed = process(
            fixture,
            textDetector { _, onComplete -> onCompletes += onComplete },
            captures = listOf(
                fixture.pending,
                PendingPixelCapture(fixture.otherPixel, fixture.otherOwner, fixture.otherBitmap)
            ),
            snapshot = fixture.twoPixelSnapshot
        )
        assertThat(processed.results).isEmpty()

        // When
        onCompletes.single()(TextDetectionOutcome.Detected(emptyList()))

        // Then
        val resolved = PixelResource.Resolved(fakeResourceId, "image/webp")
        assertThat(processed.snapshot.wireframes.map { (it as CapturedWireframe.Pixel).resource })
            .containsExactly(resolved, resolved)
        verify(mockResourceResolver).resolveResourceIdFromBitmap(any(), any())
    }

    @Test
    fun `M wait for the running detection W process { an earlier snapshot started it }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        stubResolution(fakeResourceId)
        var detections = 0
        var capturedOnComplete: ((TextDetectionOutcome) -> Unit)? = null
        val detector = textDetector { _, onComplete ->
            detections++
            capturedOnComplete = onComplete
        }
        val testedProcessor = createProcessor(detector)
        process(fixture, detector, testedProcessor = testedProcessor)
        val second = process(fixture, detector, testedProcessor = testedProcessor)

        // When
        checkNotNull(capturedOnComplete).invoke(TextDetectionOutcome.Detected(emptyList()))

        // Then
        assertThat(detections).isEqualTo(1)
        assertResolved(second.snapshot, fakeResourceId)
    }

    @Test
    fun `M downgrade the waiting capture W process { the shared detection reports Unavailable }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        var capturedOnComplete: ((TextDetectionOutcome) -> Unit)? = null
        val detector = textDetector { _, onComplete -> capturedOnComplete = onComplete }
        val testedProcessor = createProcessor(detector)
        process(fixture, detector, testedProcessor = testedProcessor)
        val second = process(fixture, detector, testedProcessor = testedProcessor)

        // When
        checkNotNull(capturedOnComplete).invoke(TextDetectionOutcome.Unavailable)

        // Then
        assertPlaceholderWithoutUpload(second.snapshot)
    }

    @Test
    fun `M downgrade the waiting capture W process { the shared detection cannot be encoded }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        stubResolution(resourceId = null)
        var capturedOnComplete: ((TextDetectionOutcome) -> Unit)? = null
        val detector = textDetector { _, onComplete -> capturedOnComplete = onComplete }
        val testedProcessor = createProcessor(detector)
        process(fixture, detector, testedProcessor = testedProcessor)
        val second = process(fixture, detector, testedProcessor = testedProcessor)

        // When
        checkNotNull(capturedOnComplete).invoke(TextDetectionOutcome.Detected(emptyList()))

        // Then
        assertThat(second.snapshot.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
    }

    @Test
    fun `M keep the placeholder and remember the result W process { the waiting capture timed out first }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        stubResolution(fakeResourceId)
        var detections = 0
        var capturedOnComplete: ((TextDetectionOutcome) -> Unit)? = null
        val detector = SwitchableDetector()
        detector.delegate = textDetector { _, onComplete ->
            detections++
            capturedOnComplete = onComplete
        }
        val testedProcessor = createProcessor(detector)
        process(fixture, detector, testedProcessor = testedProcessor)
        val second = process(fixture, detector, testedProcessor = testedProcessor)
        fakeScheduler.scheduled.forEach { it.second() }

        // When
        checkNotNull(capturedOnComplete).invoke(TextDetectionOutcome.Detected(emptyList()))
        val third = process(fixture, detector, testedProcessor = testedProcessor)

        // Then
        assertThat(second.results).hasSize(1)
        assertThat(second.snapshot.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        assertResolved(third.snapshot, fakeResourceId)
        assertThat(detections).isEqualTo(1)
        verify(mockResourceResolver).resolveResourceIdFromBitmap(any(), any())
    }

    @Test
    fun `M stop waiting W process { the waiting capture timed out }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        val mockDetection: InFlightDetections.Detection = mock()
        val mockInFlightDetections: InFlightDetections = mock {
            on { join(eq(fakeSignature), any()) } doReturn InFlightDetections.Joined.Follows(mockDetection)
        }
        val detector = textDetector { _, _ -> }
        val testedProcessor = createProcessor(detector, mockInFlightDetections)
        process(fixture, detector, testedProcessor = testedProcessor)

        // When
        fakeScheduler.scheduled.single().second()

        // Then
        verify(mockDetection).unfollow(any())
    }

    @Test
    fun `M start a new detection W process { the running one is older than the limit }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        var detections = 0
        val detector = textDetector { _, _ -> detections++ }
        val testedProcessor = createProcessor(detector)
        process(fixture, detector, testedProcessor = testedProcessor)
        fakeNowNs += InFlightDetections.DEFAULT_MAX_AGE_NS + 1

        // When
        process(fixture, detector, deadlineNs = fakeNowNs + FAKE_DEADLINE_NS, testedProcessor = testedProcessor)

        // Then
        assertThat(detections).isEqualTo(2)
    }

    @Test
    fun `M not make the next capture wait W process { the detector throws before reporting }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        whenever(mockSignatureGenerator.generateSignature(fixture.otherBitmap)) doReturn fakeSignature
        var detections = 0
        val detector = textDetector { _, _ ->
            detections++
            error("fake detector failure")
        }

        // When
        val processed = process(
            fixture,
            detector,
            captures = listOf(
                fixture.pending,
                PendingPixelCapture(fixture.otherPixel, fixture.otherOwner, fixture.otherBitmap)
            ),
            snapshot = fixture.twoPixelSnapshot
        )

        // Then
        assertThat(detections).isEqualTo(2)
        assertThat(processed.snapshot.wireframes).allMatch { it is CapturedWireframe.PrivacyPlaceholder }
    }

    @Test
    fun `M remember the result W process { the timeout passed before the capture started }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        whenever(mockSignatureGenerator.generateSignature(fixture.otherBitmap)) doReturn fakeSignature + 1
        stubResolution(fakeResourceId)
        var detections = 0
        val detector = textDetector { bitmap, onComplete ->
            detections++
            if (bitmap === fixture.bitmap) {
                fakeScheduler.scheduled.single().second()
            } else {
                onComplete(TextDetectionOutcome.Detected(emptyList()))
            }
        }
        val testedProcessor = createProcessor(detector)
        val other = PendingPixelCapture(fixture.otherPixel, fixture.otherOwner, fixture.otherBitmap)
        val first = process(
            fixture,
            detector,
            captures = listOf(fixture.pending, other),
            snapshot = fixture.twoPixelSnapshot,
            testedProcessor = testedProcessor
        )

        // When
        val next = process(
            fixture,
            detector,
            captures = listOf(other),
            snapshot = fixture.twoPixelSnapshot,
            testedProcessor = testedProcessor
        )

        // Then
        assertThat(first.snapshot.wireframes).allMatch { it is CapturedWireframe.PrivacyPlaceholder }
        assertThat(detections).isEqualTo(2)
        verify(mockResourceResolver).resolveResourceIdFromBitmap(eq(fixture.otherBitmap), any())
        verify(mockRecaptureTrigger).requestRecapture()
        val resolved = next.snapshot.wireframes.filterIsInstance<CapturedWireframe.Pixel>().single {
            it.identity ==
                fixture.otherPixel
        }
        assertThat(resolved.resource).isEqualTo(PixelResource.Resolved(fakeResourceId, "image/webp"))
    }

    @Test
    fun `M stop waiting W process { the capture already has its placeholder when it joins a running detection }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        whenever(mockSignatureGenerator.generateSignature(fixture.otherBitmap)) doReturn fakeSignature + 1
        val mockLeading: InFlightDetections.Detection = mock()
        val mockFollowed: InFlightDetections.Detection = mock()
        val mockInFlightDetections: InFlightDetections = mock {
            on { join(eq(fakeSignature), any()) } doReturn InFlightDetections.Joined.Leads(mockLeading)
            on { join(eq(fakeSignature + 1), any()) } doReturn InFlightDetections.Joined.Follows(mockFollowed)
        }
        val detector = textDetector { _, _ -> fakeScheduler.scheduled.single().second() }

        // When
        process(
            fixture,
            detector,
            captures = listOf(
                fixture.pending,
                PendingPixelCapture(fixture.otherPixel, fixture.otherOwner, fixture.otherBitmap)
            ),
            snapshot = fixture.twoPixelSnapshot,
            testedProcessor = createProcessor(detector, mockInFlightDetections)
        )

        // Then
        verify(mockFollowed).unfollow(any())
    }

    @Test
    fun `M still detect W process { the generation is over before a capture starts }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        var detections = 0
        val detector = textDetector { _, _ ->
            detections++
            fakeNowNs = FAKE_DEADLINE_NS + 1
        }

        // When
        process(
            fixture,
            detector,
            captures = listOf(
                fixture.pending,
                PendingPixelCapture(fixture.otherPixel, fixture.otherOwner, fixture.otherBitmap)
            ),
            snapshot = fixture.twoPixelSnapshot
        )

        // Then
        assertThat(detections).isEqualTo(2)
    }

    @Test
    fun `M request another recapture W process { the last snapshot resolved more captures }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        whenever(mockSignatureGenerator.generateSignature(fixture.otherBitmap)) doReturn fakeSignature + 1
        stubResolution(fakeResourceId)
        val detector = SwitchableDetector()
        val testedProcessor = createProcessor(detector)
        processLate(fixture, detector, testedProcessor, TextDetectionOutcome.Detected(emptyList()))
        var otherOnComplete: ((TextDetectionOutcome) -> Unit)? = null
        detector.delegate = textDetector { _, onComplete -> otherOnComplete = onComplete }
        process(
            fixture,
            detector,
            captures = listOf(
                fixture.pending,
                PendingPixelCapture(fixture.otherPixel, fixture.otherOwner, fixture.otherBitmap)
            ),
            snapshot = fixture.twoPixelSnapshot,
            testedProcessor = testedProcessor
        )
        fakeScheduler.scheduled.last().second()

        // When
        checkNotNull(otherOnComplete).invoke(TextDetectionOutcome.Detected(emptyList()))

        // Then
        verify(mockRecaptureTrigger, times(2)).requestRecapture()
    }

    @Test
    fun `M send the recapture that was missed W process { a result was remembered while one was awaited }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        val thirdBitmap: Bitmap = mock()
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        whenever(mockSignatureGenerator.generateSignature(fixture.otherBitmap)) doReturn fakeSignature + 1
        whenever(mockSignatureGenerator.generateSignature(thirdBitmap)) doReturn fakeSignature + 2
        stubResolution(fakeResourceId)
        val onCompletes = mutableMapOf<Bitmap, (TextDetectionOutcome) -> Unit>()
        val detector = textDetector { bitmap, onComplete -> onCompletes[bitmap] = onComplete }
        val testedProcessor = createProcessor(detector)
        process(
            fixture,
            detector,
            captures = listOf(
                fixture.pending,
                PendingPixelCapture(fixture.otherPixel, fixture.otherOwner, fixture.otherBitmap)
            ),
            snapshot = fixture.twoPixelSnapshot,
            testedProcessor = testedProcessor
        )
        fakeScheduler.scheduled.last().second()
        checkNotNull(onCompletes[fixture.bitmap]).invoke(TextDetectionOutcome.Detected(emptyList()))
        process(
            fixture,
            detector,
            captures = listOf(
                fixture.pending,
                PendingPixelCapture(fixture.otherPixel, fixture.otherOwner, thirdBitmap)
            ),
            snapshot = fixture.twoPixelSnapshot,
            testedProcessor = testedProcessor
        )
        checkNotNull(onCompletes[fixture.otherBitmap]).invoke(TextDetectionOutcome.Detected(emptyList()))
        verify(mockRecaptureTrigger).requestRecapture()

        // When
        fakeScheduler.scheduled.last().second()

        // Then
        verify(mockRecaptureTrigger, times(2)).requestRecapture()
    }

    @Test
    fun `M send the missed recapture W process { entries were remembered while a snapshot ran }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        val thirdBitmap: Bitmap = mock()
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        whenever(mockSignatureGenerator.generateSignature(fixture.otherBitmap)) doReturn fakeSignature + 1
        whenever(mockSignatureGenerator.generateSignature(thirdBitmap)) doReturn fakeSignature + 2
        stubResolution(fakeResourceId)
        val onCompletes = mutableMapOf<Bitmap, (TextDetectionOutcome) -> Unit>()
        val detector = textDetector { bitmap, onComplete -> onCompletes[bitmap] = onComplete }
        val testedProcessor = createProcessor(detector)
        process(
            fixture,
            detector,
            captures = listOf(
                fixture.pending,
                PendingPixelCapture(fixture.otherPixel, fixture.otherOwner, fixture.otherBitmap)
            ),
            snapshot = fixture.twoPixelSnapshot,
            testedProcessor = testedProcessor
        )
        fakeScheduler.scheduled.last().second()
        checkNotNull(onCompletes[fixture.bitmap]).invoke(TextDetectionOutcome.Detected(emptyList()))
        process(
            fixture,
            detector,
            captures = listOf(PendingPixelCapture(fixture.pixelIdentity, fixture.ownerIdentity, thirdBitmap)),
            testedProcessor = testedProcessor
        )
        checkNotNull(onCompletes[fixture.otherBitmap]).invoke(TextDetectionOutcome.Detected(emptyList()))
        verify(mockRecaptureTrigger).requestRecapture()

        // When
        fakeScheduler.scheduled.last().second()

        // Then
        verify(mockRecaptureTrigger, times(2)).requestRecapture()
    }

    @Test
    fun `M keep the placeholder without detecting W process { the pixels are not admitted yet }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        whenever(mockDetectionAdmission.admits(fakeSignature)) doReturn false
        var detections = 0
        val detector = textDetector { _, _ -> detections++ }

        // When
        val processed = process(fixture, detector)

        // Then
        assertPlaceholderWithoutUpload(processed.snapshot)
        assertThat(detections).isEqualTo(0)
    }

    @Test
    fun `M detect and resolve W process { the pixels are admitted }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        stubResolution(fakeResourceId)
        var detections = 0
        val detector = textDetector { _, onComplete ->
            detections++
            onComplete(TextDetectionOutcome.Detected(emptyList()))
        }

        // When
        val processed = process(fixture, detector)

        // Then
        assertResolved(processed.snapshot, fakeResourceId)
        assertThat(detections).isEqualTo(1)
        verify(mockDetectionAdmission).admits(fakeSignature)
    }

    @Test
    fun `M detect without the admission W process { the pixels have no signature }`(
        @StringForgery fakeScope: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        stubResolution("fake-resource")
        var detections = 0
        val detector = textDetector { _, onComplete ->
            detections++
            onComplete(TextDetectionOutcome.Detected(emptyList()))
        }

        // When
        process(fixture, detector)

        // Then
        assertThat(detections).isEqualTo(1)
        verify(mockDetectionAdmission, never()).admits(any())
    }

    @Test
    fun `M take the remembered resource without the admission W process { the same pixels resolved before }`(
        @StringForgery fakeScope: String,
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fixture = Fixture(fakeScope)
        whenever(mockSignatureGenerator.generateSignature(fixture.bitmap)) doReturn fakeSignature
        stubResolution(fakeResourceId)
        val detector = textDetector { _, onComplete -> onComplete(TextDetectionOutcome.Detected(emptyList())) }
        val testedProcessor = createProcessor(detector)
        process(fixture, detector, testedProcessor = testedProcessor)
        whenever(mockDetectionAdmission.admits(fakeSignature)) doReturn false

        // When
        val processed = process(fixture, detector, testedProcessor = testedProcessor)

        // Then
        assertResolved(processed.snapshot, fakeResourceId)
        verify(mockDetectionAdmission).admits(fakeSignature)
    }

    @Test
    fun `M tell the admission W process { a snapshot starts }`(@StringForgery fakeScope: String) {
        // Given
        val fixture = Fixture(fakeScope)

        // When
        process(fixture, textDetector = null, captures = emptyList())
        process(fixture, textDetector = null)

        // Then
        verify(mockDetectionAdmission, times(2)).snapshotStarted()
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

    private class SizeCheckingDetector(private val check: (widthPx: Int, heightPx: Int) -> Boolean) : TextDetector {
        val sizesAsked = mutableListOf<Pair<Int, Int>>()
        var detections = 0

        override fun detectTextRegions(bitmap: Bitmap, onComplete: (TextDetectionOutcome) -> Unit) {
            detections++
        }

        override fun canDetect(widthPx: Int, heightPx: Int): Boolean {
            sizesAsked += widthPx to heightPx
            return check(widthPx, heightPx)
        }
    }

    private class SwitchableDetector : TextDetector {
        var delegate = textDetector { _, _ -> }

        override fun detectTextRegions(bitmap: Bitmap, onComplete: (TextDetectionOutcome) -> Unit) {
            delegate.detectTextRegions(bitmap, onComplete)
        }
    }

    private fun createProcessor(
        textDetector: TextDetector?,
        inFlightDetections: InFlightDetections = InFlightDetections(CaptureTimeProvider { fakeNowNs })
    ) = PixelFallbackSnapshotProcessor(
        resourceResolver = mockResourceResolver,
        textDetector = textDetector,
        internalLogger = mockInternalLogger,
        detectionTimeoutScheduler = fakeScheduler,
        recaptureTrigger = mockRecaptureTrigger,
        inFlightDetections = inFlightDetections,
        detectionAdmission = mockDetectionAdmission,
        signatureGenerator = mockSignatureGenerator,
        canvasWrapper = mockCanvasWrapper
    )

    // Runs a capture whose detector only reports after the detection timeout has fired.
    private fun processLate(
        fixture: Fixture,
        detector: SwitchableDetector,
        testedProcessor: PixelFallbackSnapshotProcessor,
        outcome: TextDetectionOutcome,
        bitmap: Bitmap = fixture.bitmap
    ): Processed {
        var capturedOnComplete: ((TextDetectionOutcome) -> Unit)? = null
        detector.delegate = textDetector { _, onComplete -> capturedOnComplete = onComplete }
        val processed = process(
            fixture,
            detector,
            captures = listOf(PendingPixelCapture(fixture.pixelIdentity, fixture.ownerIdentity, bitmap)),
            testedProcessor = testedProcessor
        )
        fakeScheduler.scheduled.last().second()
        checkNotNull(capturedOnComplete).invoke(outcome)
        return processed
    }

    private fun process(
        fixture: Fixture,
        textDetector: TextDetector?,
        captures: List<PendingPixelCapture> = listOf(fixture.pending),
        snapshot: CapturedFullSnapshot = fixture.snapshot,
        deadlineNs: Long = FAKE_DEADLINE_NS,
        results: MutableList<SnapshotProcessingResult> = mutableListOf(),
        testedProcessor: PixelFallbackSnapshotProcessor = createProcessor(textDetector)
    ): Processed {
        val work = testedProcessor.process(
            SnapshotProcessingRequest(generationContext(deadlineNs), snapshot, captures, fixture.identityFactory),
            SnapshotProcessingCallback { results += it }
        )
        return Processed(work, results)
    }

    // The owner is only reachable through the processing callback, which the snapshot's captures hold.
    private fun processWithCallbackOwner(
        fixture: Fixture,
        testedProcessor: PixelFallbackSnapshotProcessor
    ): WeakReference<Any> {
        val owner = Any()
        testedProcessor.process(
            SnapshotProcessingRequest(
                generationContext(FAKE_DEADLINE_NS),
                fixture.snapshot,
                listOf(fixture.pending),
                fixture.identityFactory
            ),
            SnapshotProcessingCallback { owner.hashCode() }
        )
        return WeakReference(owner)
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
        const val GC_ROUNDS = 5
    }
}
