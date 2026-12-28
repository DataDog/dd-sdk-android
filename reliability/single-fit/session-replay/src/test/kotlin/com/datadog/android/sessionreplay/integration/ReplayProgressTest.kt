/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.integration

import android.content.Context
import android.graphics.Bitmap
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedChild
import com.datadog.android.internal.sessionreplay.composition.CapturedLayer
import com.datadog.android.internal.sessionreplay.composition.CapturedLayerKind
import com.datadog.android.internal.sessionreplay.composition.CapturedShapeStyle
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.internal.async.DataQueueHandler
import com.datadog.android.sessionreplay.internal.composition.CancellableCaptureWork
import com.datadog.android.sessionreplay.internal.composition.CaptureMainThreadExecutor
import com.datadog.android.sessionreplay.internal.composition.CaptureTaskScheduler
import com.datadog.android.sessionreplay.internal.composition.CaptureTimeProvider
import com.datadog.android.sessionreplay.internal.composition.CapturedFullSnapshot
import com.datadog.android.sessionreplay.internal.composition.CapturedNativeSnapshot
import com.datadog.android.sessionreplay.internal.composition.CapturedSnapshotProcessor
import com.datadog.android.sessionreplay.internal.composition.CapturedSnapshotProducer
import com.datadog.android.sessionreplay.internal.composition.CapturedViewportSize
import com.datadog.android.sessionreplay.internal.composition.ChainedCapturedSnapshotProcessor
import com.datadog.android.sessionreplay.internal.composition.CompletedSnapshotConsumer
import com.datadog.android.sessionreplay.internal.composition.DefaultCapturedIdentityFactory
import com.datadog.android.sessionreplay.internal.composition.DetectionAdmission
import com.datadog.android.sessionreplay.internal.composition.InFlightDetections
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCapture
import com.datadog.android.sessionreplay.internal.composition.PixelCaptureKind
import com.datadog.android.sessionreplay.internal.composition.PixelFallbackSnapshotProcessor
import com.datadog.android.sessionreplay.internal.composition.RecaptureTrigger
import com.datadog.android.sessionreplay.internal.composition.SnapshotCaptureOrchestrator
import com.datadog.android.sessionreplay.internal.composition.SnapshotProcessingResult
import com.datadog.android.sessionreplay.internal.recorder.resources.BitmapCachesManager
import com.datadog.android.sessionreplay.internal.recorder.resources.BitmapPool
import com.datadog.android.sessionreplay.internal.recorder.resources.BitmapSignatureGenerator
import com.datadog.android.sessionreplay.internal.recorder.resources.ImageCompression
import com.datadog.android.sessionreplay.internal.recorder.resources.ImageWorkExecutor
import com.datadog.android.sessionreplay.internal.recorder.resources.MD5HashGenerator
import com.datadog.android.sessionreplay.internal.recorder.resources.PendingImageRequests
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceDrawableKeyGenerator
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceItemCreationHandler
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceResolver
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourcesLRUCache
import com.datadog.android.sessionreplay.internal.utils.DrawableUtils
import com.datadog.android.sessionreplay.internal.utils.PathUtils
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import com.datadog.android.sessionreplay.recorder.privacy.TextDetector
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@Extensions(ExtendWith(ForgeExtension::class), ExtendWith(MockitoExtension::class))
@MockitoSettings(strictness = Strictness.LENIENT)
internal class ReplayProgressTest {
    @Mock
    lateinit var mockLogger: InternalLogger

    @Mock
    lateinit var mockContext: Context

    @Mock
    lateinit var mockQueue: DataQueueHandler

    @Mock
    lateinit var mockSdkVersion: BuildSdkVersionProvider

    @StringForgery(regex = "[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
    lateinit var fakeScope: String

    @AfterEach
    fun releaseInlineMockState() {
        Mockito.framework().clearInlineMocks()
    }

    @ParameterizedTest
    @ValueSource(ints = [201, 501, 1025]) // Remembered, admission, and recent-registration history capacity + 1.
    fun `M resolve fixed-order N plus one inputs and become idle W requestCapture { successful on-time slots }`(
        fakeCount: Int
    ) {
        // Given
        val tested = Scenario(fakeCount)

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
    }

    @ParameterizedTest
    @ValueSource(ints = [201, 501, 1025])
    fun `M resolve undetected N plus one inputs and become idle W requestCapture`(fakeCount: Int) {
        // Given
        val tested = Scenario(fakeCount, skipsTextDetection = true)

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertEachInputEncodedOnce()
    }

    @Test
    fun `M encode source images once and become idle W requestCapture`() {
        // Given
        val tested = Scenario(201, pixelKind = PixelCaptureKind.SOURCE_IMAGE)

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertEachInputEncodedOnce()
    }

    @Test
    fun `M share expired raw encodings and become idle W requestCapture`() {
        // Given
        val tested = Scenario(201, skipsTextDetection = true, workerStallNs = 180 * MS)

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertEachInputEncodedOnce()
    }

    @Test
    fun `M allow a fresh request after failed encoding W requestCapture`() {
        // Given
        val tested = Scenario(1, skipsTextDetection = true, failedEncodings = 1)
        tested.startAndDrain()
        tested.assertFailedClosedAndIdle()

        // When
        tested.changeInputAndDrain(1)

        // Then
        tested.assertResolvedAndIdle()
    }

    @Test
    fun `M fail closed and become idle W requestCapture { permanent raw encoding failure }`() {
        // Given
        val tested = Scenario(9, skipsTextDetection = true, failedEncodings = Int.MAX_VALUE)

        // When
        tested.startAndDrain()

        // Then
        tested.assertFailedClosedAndIdle()
    }

    @Test
    fun `M keep shared raw results from restarting capture W requestCapture { recording stops }`() {
        // Given
        val tested = Scenario(9, skipsTextDetection = true, workerStallNs = 180 * MS, stopAtNs = 100 * MS)

        // When
        tested.startAndDrain()

        // Then
        tested.assertStoppedAndIdle(expectedCaptures = 1)
    }

    @Test
    fun `M allow a fresh request after executor rejection W requestCapture`() {
        // Given
        val tested = Scenario(1, skipsTextDetection = true)
        tested.rejectNextSubmission()
        tested.startAndDrain()
        tested.assertFailedClosedAndIdle()

        // When
        tested.changeInputAndDrain(1)

        // Then
        tested.assertResolvedAndIdle()
    }

    @Test
    fun `M respect joined raster budget and become idle W requestCapture { fresh raw rasters }`() {
        // Given
        val tested = Scenario(
            9,
            bitmapWidth = 1024,
            bitmapHeight = 2048,
            workerStallNs = 180 * MS,
            skipsTextDetection = true,
            freshRasters = true
        )

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertEachInputEncodedOnce()
        tested.assertByteBudgetWasExhausted()
    }

    @Test
    fun `M retry byte-budget refusals and become idle W requestCapture { worker completes on time }`() {
        // Given
        val tested = Scenario(9, bitmapWidth = 1024, bitmapHeight = 2048, detectorSlots = 9)

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertByteBudgetWasExhausted()
    }

    @Test
    fun `M reuse late encodings and become idle W requestCapture { worker stalls beyond generation deadline }`() {
        // Given
        val tested = Scenario(9, bitmapWidth = 1024, bitmapHeight = 2048, workerStallNs = 180 * MS, detectorSlots = 9)

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
    }

    @Test
    fun `M stop retrying and fail closed W requestCapture { permanent detector failures }`() {
        // Given
        val tested = Scenario(501, permanentDetectionFailure = true)

        // When
        tested.startAndDrain()

        // Then
        tested.assertFailedClosedAndIdle()
    }

    @Test
    fun `M keep late encodings from restarting capture W requestCapture { recording stops while worker stalls }`() {
        // Given
        val tested = Scenario(9, workerStallNs = 180 * MS, stopAtNs = 500 * MS)

        // When
        tested.startAndDrain()

        // Then
        tested.assertStoppedAndIdle()
    }

    @Test
    fun `M resolve changed input sizes and become idle W requestCapture { large small large snapshots }`() {
        // Given
        val tested = Scenario(501)
        tested.startAndDrain()
        tested.assertResolvedAndIdle()

        // When
        tested.changeInputAndDrain(1)
        tested.assertResolvedAndIdle()
        tested.changeInputAndDrain(501)

        // Then
        tested.assertResolvedAndIdle()
    }

    @Test
    fun `M make bounded progress across fixed-order cycles W requestCapture { job capacity plus one }`() {
        // Given
        val tested = Scenario(65, skipsTextDetection = true)

        // When
        tested.startAndDrain()
        repeat(3) { tested.changeInputAndDrain(65) }

        // Then
        tested.assertResolvedAndIdle()
        tested.assertEachInputEncodedOnce()
    }

    @Test
    fun `M reach the tail after a failed prefix W requestCapture { first job batch fails }`() {
        // Given
        val tested = Scenario(65, skipsTextDetection = true, failedEncodings = 64)

        // When
        tested.startAndDrain()

        // Then
        tested.assertFailedPrefixAndIdle(64)
        tested.assertEachInputEncodedOnce()
        tested.changeInputAndDrain(65)
        tested.assertResolvedAndIdle()
    }

    @Test
    fun `M finish a finite failed pass W requestCapture { more failures than job slots }`() {
        // Given
        val tested = Scenario(1025, skipsTextDetection = true, failedEncodings = Int.MAX_VALUE)

        // When
        tested.startAndDrain()

        // Then
        tested.assertFailedClosedAndIdle(maxCaptures = 17)
        tested.assertEachInputEncodedOnce()
    }

    @Test
    fun `M wake a blocked owner and become idle W requestCapture { shared image executor }`() {
        // Given
        val fakeLoop = ReplayTestScheduler()
        val fakeWorker = ReplayImageWorker(fakeLoop, 0)
        val testedExecutor = ImageWorkExecutor(fakeWorker)
        val first = Scenario(
            64,
            skipsTextDetection = true,
            loop = fakeLoop,
            worker = fakeWorker,
            imageExecutor = testedExecutor
        )
        val second = Scenario(
            65,
            skipsTextDetection = true,
            loop = fakeLoop,
            worker = fakeWorker,
            imageExecutor = testedExecutor
        )

        // When
        first.start()
        second.start()
        fakeLoop.drain()

        // Then
        first.assertResolvedAndIdle()
        second.assertResolvedAndIdle()
        assertThat(fakeWorker.peakPending).isEqualTo(64)
        assertThat(fakeWorker.submitted).isEqualTo(129)
    }

    @Test
    fun `M remove a stopped owner wakeup W requestCapture { all shared slots occupied }`() {
        // Given
        val fakeLoop = ReplayTestScheduler()
        val fakeWorker = ReplayImageWorker(fakeLoop, 180 * MS)
        val testedExecutor = ImageWorkExecutor(fakeWorker)
        val first = Scenario(
            64,
            skipsTextDetection = true,
            loop = fakeLoop,
            worker = fakeWorker,
            imageExecutor = testedExecutor
        )
        val second = Scenario(
            65,
            skipsTextDetection = true,
            stopAtNs = 100 * MS,
            loop = fakeLoop,
            worker = fakeWorker,
            imageExecutor = testedExecutor
        )

        // When
        first.start()
        second.start()
        fakeLoop.drain()

        // Then
        first.assertResolvedAndIdle()
        second.assertStoppedAndIdle(expectedCaptures = 1)
        assertThat(fakeWorker.peakPending).isEqualTo(64)
        assertThat(fakeWorker.submitted).isEqualTo(64)
    }

    @ParameterizedTest
    @ValueSource(ints = [65, 201, 1025])
    fun `M refresh expired prefix W requestCapture { retention ends between image batches }`(fakeCount: Int) {
        // Given
        val fakeLoop = ReplayTestScheduler()
        val tested = Scenario(fakeCount, skipsTextDetection = true, loop = fakeLoop)
        fakeLoop.schedule(128 * MS + MS / 2) { tested.expireResources() }

        // When
        tested.startAndDrain()

        // Then
        tested.assertQuiescent()
        tested.assertResolvedAndIdle()
        tested.assertRefreshedOnce(64)
    }

    @Test
    fun `M finish a failed refresh pass W requestCapture { expired prefix fails encoding }`() {
        // Given
        val fakeLoop = ReplayTestScheduler()
        val tested = Scenario(65, skipsTextDetection = true, loop = fakeLoop)
        fakeLoop.schedule(128 * MS + MS / 2) { tested.expireResources(failures = Int.MAX_VALUE) }

        // When
        tested.startAndDrain()

        // Then
        tested.assertFailedClosedAndIdle()
        tested.assertRefreshedOnce(64)
    }

    @Test
    fun `M bound downstream writes and become idle W requestCapture { raw images and context stalled }`() {
        // Given
        val tested = Scenario(1025, skipsTextDetection = true, resourceContextDelayNs = 2000 * MS)

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertEachInputEncodedOnce()
        tested.assertResourceWrites(1025)
    }

    @Test
    fun `M bound downstream writes and become idle W requestCapture { detected images and persistence stalled }`() {
        // Given
        val tested = Scenario(1025, resourcePersistenceDelayNs = 2000 * MS)

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertEachInputEncodedOnce()
        tested.assertResourceWrites(1025)
    }

    @Test
    fun `M reach the tail and become idle W requestCapture { downstream writes fail }`() {
        // Given
        val tested = Scenario(65, skipsTextDetection = true, failedResourceWrites = 64)

        // When
        tested.startAndDrain()

        // Then
        tested.assertFailedPrefixAndIdle(64)
        tested.assertResourceWrites(1)
    }

    @Test
    fun `M reach the detected tail and become idle W requestCapture { downstream prefix fails }`() {
        // Given
        val tested = Scenario(65, failedResourceWrites = 8)

        // When
        tested.startAndDrain()

        // Then
        tested.assertFailedPrefixAndIdle(8)
        tested.assertEachInputEncodedOnce()
        tested.assertResourceWrites(57)

        // When
        tested.changeInputAndDrain(65)

        // Then
        tested.assertResolvedAndIdle()
        tested.assertResourceWrites(65)
    }

    @Test
    fun `M finish a finite detected pass W requestCapture { downstream writes all fail }`() {
        // Given
        val tested = Scenario(65, failedResourceWrites = Int.MAX_VALUE)

        // When
        tested.startAndDrain()

        // Then
        tested.assertFailedPrefixAndIdle(65)
        tested.assertEachInputEncodedOnce()
        tested.assertResourceWrites(0)
    }

    @Test
    fun `M bound encoded bytes and become idle W requestCapture { byte-limited resources and persistence stalled }`() {
        // Given
        val tested = Scenario(
            65,
            bitmapWidth = 1024,
            bitmapHeight = 1024,
            skipsTextDetection = true,
            resourcePersistenceDelayNs = 2000 * MS,
            encodedResourceBytes = 64 * 1024,
            encodedByteBudget = 256L * 1024,
            encodedResourceLimit = 128L * 1024
        )

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertEachInputEncodedOnce()
        tested.assertResourceWrites(65)
    }

    @Test
    fun `M refresh expired storage membership and become idle W requestCapture { pending storage batch }`() {
        // Given
        val loop = ReplayTestScheduler()
        val tested = Scenario(65, skipsTextDetection = true, resourcePersistenceDelayNs = 2000 * MS, loop = loop)
        loop.schedule(2070 * MS) { tested.expireResources() }

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertResourceWrites(65)
    }

    @Test
    fun `M resolve fresh images W requestCapture { another owner cancels a full physical queue }`() {
        // Given
        val delegate = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, LinkedBlockingDeque<Runnable>(64))
        val shared = ImageWorkExecutor(delegate)
        val oldOwner = shared.owner()
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val registered = CountDownLatch(1)
        val tested =
            Scenario(32, skipsTextDetection = true, imageExecutor = shared, onRegistered = { registered.countDown() })
        try {
            requireNotNull(oldOwner.reserve()).execute({
                entered.countDown()
                check(resume.await(10, TimeUnit.SECONDS))
            }, {})
            check(entered.await(10, TimeUnit.SECONDS))
            repeat(63) { requireNotNull(oldOwner.reserve()).execute({}, {}) }

            // When
            oldOwner.close(cancelQueued = true)
            tested.startAndDrain()
        } finally {
            resume.countDown()
            check(registered.await(10, TimeUnit.SECONDS))
            shared.shutdown()
            check(shared.awaitTermination(10, TimeUnit.SECONDS))
        }

        tested.drainAfterWorker()

        // Then
        tested.assertQuiescent()
        tested.assertResolvedAndIdle()
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 65])
    fun `M resolve after a missed deadline W requestCapture { first pixel stage starts after expiry }`(count: Int) {
        // Given
        val tested = Scenario(count, skipsTextDetection = true, firstConstructionDelayNs = 91 * MS)

        // When
        tested.startAndDrain()

        // Then
        tested.assertQuiescent()
        tested.assertResolvedAndIdle()
    }

    @Test
    fun `M drain mixed resources and become idle W requestCapture { custom backlog and quiet screen }`() {
        // Given
        val tested = Scenario(65, resourceContextDelayNs = 2000 * MS)
        tested.enqueueCustomResources(65)

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertResourceWrites(130)
        tested.assertEachInputEncodedOnce()
    }

    private inner class Scenario(
        private var count: Int,
        bitmapWidth: Int = 2,
        bitmapHeight: Int = 2,
        workerStallNs: Long = 0,
        resourceContextDelayNs: Long = 0,
        resourcePersistenceDelayNs: Long = 0,
        failedResourceWrites: Int = 0,
        encodedResourceBytes: Int = ResourceWriteFixture.ENCODED_BYTES,
        firstConstructionDelayNs: Long = 0,
        private val encodedByteBudget: Long? = null,
        encodedResourceLimit: Long = 10L * 1024 * 1024,
        detectorSlots: Int = DETECTOR_SLOTS,
        private val permanentDetectionFailure: Boolean = false,
        private val stopAtNs: Long? = null,
        private val skipsTextDetection: Boolean = false,
        private val pixelKind: PixelCaptureKind = PixelCaptureKind.MIXED,
        private var failedEncodings: Int = 0,
        private val freshRasters: Boolean = false,
        private val loop: ReplayTestScheduler = ReplayTestScheduler(),
        private val worker: ReplayImageWorker = ReplayImageWorker(loop, workerStallNs),
        imageExecutor: ExecutorService = worker,
        onRegistered: () -> Unit = {}
    ) {
        private val compression: ImageCompression = mock()
        private val resolver: ResourceResolver
        private val registered = mutableSetOf<String>()
        private val contentResources = mutableMapOf<Int, String>()
        private val resourceExecutor = imageExecutor as? ImageWorkExecutor ?: if (encodedByteBudget == null) {
            ImageWorkExecutor(imageExecutor)
        } else {
            ImageWorkExecutor(
                imageExecutor,
                maxEncodedBytes = encodedByteBudget,
                maxResourceBytes = encodedResourceLimit
            )
        }
        private val storedResources = if (resourceContextDelayNs > 0 || resourcePersistenceDelayNs > 0 ||
            failedResourceWrites > 0
        ) {
            ResourceWriteFixture(
                loop,
                mockLogger,
                resourceExecutor,
                resourceContextDelayNs,
                resourcePersistenceDelayNs,
                failedResourceWrites
            ) {
                    id,
                    resourceId
                ->
                contentResources[id] = resourceId; registered.add(resourceId)
            }
        } else {
            null
        }
        private val contentIds = IdentityHashMap<Bitmap, Int>()
        private val identityFactory = DefaultCapturedIdentityFactory(RumViewIdentityScope(fakeScope))
        private val windowIdentity = identityFactory.window("window")
        private val owners = List(count) { identityFactory.view(windowIdentity, "view-$it") }
        private val identities = owners.map { identityFactory.imageWireframe(it) }
        private val bounds = CapturedBounds(0, 0, bitmapWidth.toLong(), bitmapHeight.toLong())
        private val bitmaps: List<Bitmap>
        private var constructionDelayNs = firstConstructionDelayNs
        private var captures = 0
        private var activeDetections = 0
        private var successfulDetections = 0
        private var resourceRecaptures = 0
        private var bitmapCopies = 0
        private var compressions = 0
        private val encodingAttempts = mutableMapOf<Int, Int>()
        private var latestSnapshot: CapturedFullSnapshot? = null
        private val orchestrator: SnapshotCaptureOrchestrator

        init {
            whenever(mockSdkVersion.isAtLeastO) doReturn true
            bitmaps = if (freshRasters) emptyList() else List(count) { capturedBitmap(it) }
            whenever(compression.compressBitmap(any())) doAnswer {
                compressions++
                val id = checkNotNull(contentIds[it.getArgument<Bitmap>(0)])
                encodingAttempts[id] = (encodingAttempts[id] ?: 0) + 1
                if (failedEncodings > 0) {
                    failedEncodings--
                    byteArrayOf()
                } else {
                    val content = checkNotNull(contentIds[it.getArgument<Bitmap>(0)]).toString()
                    (if (storedResources == null) content else content.padEnd(encodedResourceBytes, ' '))
                        .toByteArray()
                }
            }
            val caches =
                BitmapCachesManager(ResourcesLRUCache(), BitmapPool(), mockLogger, ResourceDrawableKeyGenerator())
            resolver = ResourceResolver(
                applicationContext = mockContext,
                bitmapCachesManager = caches,
                pathUtils = PathUtils(mockLogger, caches),
                threadPoolExecutor = resourceExecutor,
                drawableUtils = DrawableUtils(mockLogger, caches),
                webPImageCompression = compression,
                logger = mockLogger,
                md5HashGenerator = MD5HashGenerator(mockLogger),
                recordedDataQueueHandler = mockQueue,
                resourceItemCreationHandler = ResourceItemCreationHandler(
                    mockQueue,
                    registerResource = { id, data, result ->
                        val storage = storedResources
                        if (storage == null) {
                            registered += id
                            contentResources[String(data).toInt()] = id
                            result(true)
                            onRegistered()
                        } else {
                            storage.register(id, data, result)
                        }
                    },
                    resourceIdIsCurrent = { storedResources?.isCurrent(it) ?: (it in registered) }
                ),
                pendingImageRequests = PendingImageRequests(mockLogger, mockSdkVersion),
                buildSdkVersionProvider = mockSdkVersion,
                resourceIdIsCurrent = { storedResources?.isCurrent(it) ?: (it in registered) }
            )
            lateinit var capture: SnapshotCaptureOrchestrator
            val retry = RecaptureTrigger { resourceRecaptures++; capture.requestRecapture() }
            val pixels = PixelFallbackSnapshotProcessor(
                resourceResolver = resolver,
                textDetector = object : TextDetector {
                    override fun detectTextRegions(bitmap: Bitmap, onComplete: (TextDetectionOutcome) -> Unit) {
                        if (activeDetections == detectorSlots) {
                            onComplete(TextDetectionOutcome.Unavailable)
                        } else {
                            activeDetections++
                            loop.schedule(MS) {
                                activeDetections--
                                if (permanentDetectionFailure) {
                                    onComplete(TextDetectionOutcome.Unavailable)
                                } else {
                                    successfulDetections++
                                    onComplete(TextDetectionOutcome.Detected(emptyList()))
                                }
                            }
                        }
                    }
                },
                internalLogger = mockLogger,
                detectionTimeoutScheduler = loop,
                recaptureTrigger = retry,
                inFlightDetections = InFlightDetections(timeProvider = loop),
                detectionAdmission = DetectionAdmission(loop, retry),
                signatureGenerator = object : BitmapSignatureGenerator {
                    override fun generateSignature(bitmap: Bitmap): Long? = contentIds[bitmap]?.toLong()
                }
            )
            val construction = CapturedSnapshotProcessor { request, callback ->
                val ownerLayers = owners.take(count).mapIndexed { index, owner ->
                    CapturedLayer(
                        owner,
                        CapturedLayerKind.NATIVE_VIEW,
                        boundsFor(index),
                        listOf(CapturedChild.Wireframe(identities[index]))
                    )
                }
                val viewportBounds = CapturedBounds(0, 0, 1080, 2048)
                val window = CapturedLayer(
                    windowIdentity,
                    CapturedLayerKind.WINDOW_ROOT,
                    viewportBounds,
                    ownerLayers.map { CapturedChild.Layer(it.identity) }
                )
                val root = CapturedLayer(
                    identityFactory.screenRoot(),
                    CapturedLayerKind.SYNTHETIC_SCREEN_ROOT,
                    viewportBounds,
                    listOf(CapturedChild.Layer(windowIdentity))
                )
                val wireframes = identities.take(count).mapIndexed { index, identity ->
                    CapturedWireframe.Pixel(
                        identity,
                        boundsFor(index),
                        style = CapturedShapeStyle(opacity = 0.5),
                        resource = PixelResource.Unresolved
                    )
                }
                if (constructionDelayNs > 0) {
                    loop.elapse(constructionDelayNs - 2 * MS)
                    check(request.generation.isActive())
                    loop.elapse(2 * MS)
                    constructionDelayNs = 0
                }
                callback.onProcessed(
                    SnapshotProcessingResult.Completed(
                        request.generation.id,
                        CapturedFullSnapshot(
                            loop.nowNs,
                            identityFactory.scope,
                            root,
                            listOf(window) + ownerLayers,
                            wireframes,
                            CapturedViewportSize(1080, 2048)
                        )
                    )
                )
                CancellableCaptureWork.NONE
            }
            capture = SnapshotCaptureOrchestrator(
                producer = CapturedSnapshotProducer {
                    captures++
                    val captured = if (freshRasters) List(count) { capturedBitmap(it) } else bitmaps.take(count)
                    CapturedNativeSnapshot(
                        loop.nowNs,
                        identityFactory.scope,
                        emptyList(),
                        CapturedViewportSize(1080, 2048),
                        captured.mapIndexed { index, bitmap ->
                            PendingPixelCapture(
                                identities[index],
                                owners[index],
                                bitmap,
                                skipsTextDetection = skipsTextDetection,
                                kind = pixelKind
                            )
                        },
                        identityFactory
                    )
                },
                processor = ChainedCapturedSnapshotProcessor(construction, pixels),
                consumer = CompletedSnapshotConsumer {
                    if (it.generation.tryAccept()) latestSnapshot = it.snapshot
                },
                timeProvider = loop,
                captureScheduler = loop,
                mainThreadExecutor = CaptureMainThreadExecutor { it(); CancellableCaptureWork.NONE },
                expiryScheduler = loop,
                internalLogger = mockLogger
            )
            orchestrator = capture
        }

        fun start() {
            orchestrator.start()
            orchestrator.requestCapture()
            stopAtNs?.let { loop.schedule(it) { resolver.stopImageWork(); orchestrator.stop() } }
        }

        fun drainAfterWorker() { loop.drain() }

        fun expireResources(failures: Int = 0) {
            registered.clear()
            storedResources?.expireWindow()
            failedEncodings = failures
        }

        fun assertRefreshedOnce(refreshedCount: Int) {
            assertThat(encodingAttempts).isEqualTo(
                (0 until count).associateWith { if (it < refreshedCount) 2 else 1 }
            )
            assertThat(worker.submitted).isEqualTo(count + refreshedCount)
            assertThat(worker.peakPending).isLessThanOrEqualTo(64)
        }

        fun assertQuiescent() { assertIdle() }

        fun enqueueCustomResources(count: Int) { checkNotNull(storedResources).registerCustomBatch(count) }

        fun assertResourceWrites(expectedCount: Int) {
            checkNotNull(storedResources).assertBoundedAndIdle(expectedCount)
        }

        fun startAndDrain() {
            start()
            loop.drain()
            println(
                "progress inputs=$count captures=$captures detections=$successfulDetections " +
                    "registered=${registered.size} dispatches=${worker.submitted} " +
                    "copies=$bitmapCopies compressions=$compressions " +
                    "workerPeak=${worker.peakPending} events=${loop.executed}"
            )
        }

        fun assertResolvedAndIdle() {
            val resolved = checkNotNull(latestSnapshot).wireframes.filterIsInstance<CapturedWireframe.Pixel>()
                .count { it.resource is PixelResource.Resolved }
            assertThat(
                resolved
            ).describedAs("captures=$captures, successes=$successfulDetections, retries=$resourceRecaptures")
                .isEqualTo(count)
            val byId = checkNotNull(latestSnapshot).wireframes.filterIsInstance<CapturedWireframe.Pixel>()
                .associateBy { it.identity.wireId }
            identities.take(count).forEachIndexed { index, identity ->
                assertThat(byId[identity.wireId]?.resource)
                    .isEqualTo(PixelResource.Resolved(checkNotNull(contentResources[index]), "image/webp"))
            }
            if (skipsTextDetection || pixelKind == PixelCaptureKind.SOURCE_IMAGE) {
                assertThat(successfulDetections).isZero()
            }
            assertIdle()
        }

        fun changeInputAndDrain(newCount: Int) {
            count = newCount
            orchestrator.requestCapture()
            loop.drain()
        }

        fun assertFailedClosedAndIdle(maxCaptures: Int = 4) {
            assertThat(registered).isEmpty()
            assertThat(checkNotNull(latestSnapshot).wireframes).hasSize(count)
                .allMatch { it is CapturedWireframe.PrivacyPlaceholder }
            assertThat(captures).isLessThanOrEqualTo(maxCaptures)
            assertIdle()
        }

        fun assertFailedPrefixAndIdle(failedCount: Int) {
            val wireframes = checkNotNull(latestSnapshot).wireframes
            assertThat(wireframes.filterIsInstance<CapturedWireframe.PrivacyPlaceholder>()).hasSize(failedCount)
            assertThat(wireframes.filterIsInstance<CapturedWireframe.Pixel>()).hasSize(count - failedCount)
            assertThat(registered).hasSize(count - failedCount)
            assertIdle()
        }

        fun assertStoppedAndIdle(expectedCaptures: Int = 2) {
            assertThat(captures).isEqualTo(expectedCaptures)
            assertIdle()
        }

        private fun assertIdle() {
            assertThat(activeDetections).isZero()
            assertThat(worker.pending).isZero()
            val completedCaptures = captures
            loop.drain()
            assertThat(captures).isEqualTo(completedCaptures)
            assertThat(loop.pending).isZero()
        }

        fun rejectNextSubmission() {
            worker.rejectNext = true
        }

        fun assertByteBudgetWasExhausted() {
            if (!skipsTextDetection) assertThat(successfulDetections).isEqualTo(worker.submitted + 1)
            assertThat(worker.peakPending).isEqualTo(8)
        }

        fun assertEachInputEncodedOnce() {
            assertThat(bitmapCopies).isEqualTo(count)
            assertThat(compressions).isEqualTo(count)
            assertThat(encodingAttempts).isEqualTo((0 until count).associateWith { 1 })
            if (encodedByteBudget == null) {
                assertThat(worker.submitted).isEqualTo(count)
            } else {
                assertThat(worker.submitted).isBetween(count, count * 2)
            }
            assertThat(worker.peakPending).isLessThanOrEqualTo(64)
        }

        private fun boundsFor(index: Int): CapturedBounds = if (bounds.width == 2L && bounds.height == 2L) {
            bounds.copy(x = (index % 32) * 2L, y = (index / 32) * 2L)
        } else {
            bounds
        }

        private fun capturedBitmap(id: Int): Bitmap = bitmap(id, bounds.width.toInt(), bounds.height.toInt()).also {
            whenever(it.generationId) doAnswer { captures }
            whenever(it.copy(Bitmap.Config.ARGB_8888, false)) doAnswer {
                bitmapCopies++
                bitmap(id, bounds.width.toInt(), bounds.height.toInt())
            }
        }

        private fun bitmap(id: Int, width: Int, height: Int): Bitmap = mock<Bitmap> {
            on { this.width } doReturn width
            on { this.height } doReturn height
            on { config } doReturn Bitmap.Config.ARGB_8888
            on { hasAlpha() } doReturn true
        }.also { contentIds[it] = id }
    }

    private companion object {
        const val MS = 1_000_000L
        const val DETECTOR_SLOTS = 8
    }
}
