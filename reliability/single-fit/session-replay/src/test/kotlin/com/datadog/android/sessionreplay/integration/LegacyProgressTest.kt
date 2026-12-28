/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.integration

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.util.DisplayMetrics
import android.view.View
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.MapperTypeWrapper
import com.datadog.android.sessionreplay.R
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.TouchPrivacy
import com.datadog.android.sessionreplay.internal.TouchPrivacyManager
import com.datadog.android.sessionreplay.internal.async.RecordedDataQueueHandler
import com.datadog.android.sessionreplay.internal.async.SnapshotRecordedDataQueueItem
import com.datadog.android.sessionreplay.internal.composition.CancellableCaptureWork
import com.datadog.android.sessionreplay.internal.composition.CaptureMainThreadExecutor
import com.datadog.android.sessionreplay.internal.composition.CapturedFullSnapshot
import com.datadog.android.sessionreplay.internal.composition.CapturedNativeSnapshot
import com.datadog.android.sessionreplay.internal.composition.CapturedNativeView
import com.datadog.android.sessionreplay.internal.composition.CapturedNativeWindow
import com.datadog.android.sessionreplay.internal.composition.CapturedSnapshotProducer
import com.datadog.android.sessionreplay.internal.composition.CapturedViewportSize
import com.datadog.android.sessionreplay.internal.composition.ChainedCapturedSnapshotProcessor
import com.datadog.android.sessionreplay.internal.composition.CompletedSnapshotConsumer
import com.datadog.android.sessionreplay.internal.composition.DefaultCapturedIdentityFactory
import com.datadog.android.sessionreplay.internal.composition.DetectionAdmission
import com.datadog.android.sessionreplay.internal.composition.ExecutorCapturedSnapshotProcessor
import com.datadog.android.sessionreplay.internal.composition.ImageProgressSnapshotProducer
import com.datadog.android.sessionreplay.internal.composition.InFlightDetections
import com.datadog.android.sessionreplay.internal.composition.PixelFallbackSnapshotProcessor
import com.datadog.android.sessionreplay.internal.composition.RecaptureTrigger
import com.datadog.android.sessionreplay.internal.composition.SnapshotCaptureOrchestrator
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedMappingContext
import com.datadog.android.sessionreplay.internal.composition.mapper.LegacyCapturedViewMapper
import com.datadog.android.sessionreplay.internal.composition.mapper.PendingViewMapping
import com.datadog.android.sessionreplay.internal.processor.RecordedDataProcessor
import com.datadog.android.sessionreplay.internal.processor.RumContextDataHandler
import com.datadog.android.sessionreplay.internal.recorder.Debouncer
import com.datadog.android.sessionreplay.internal.recorder.SnapshotProducer
import com.datadog.android.sessionreplay.internal.recorder.TreeViewTraversal
import com.datadog.android.sessionreplay.internal.recorder.ViewUtilsInternal
import com.datadog.android.sessionreplay.internal.recorder.listener.WindowsOnDrawListener
import com.datadog.android.sessionreplay.internal.recorder.mapper.HiddenViewMapper
import com.datadog.android.sessionreplay.internal.recorder.resources.BitmapCachesManager
import com.datadog.android.sessionreplay.internal.recorder.resources.BitmapPool
import com.datadog.android.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper
import com.datadog.android.sessionreplay.internal.recorder.resources.ImageCompression
import com.datadog.android.sessionreplay.internal.recorder.resources.ImageTypeResolver
import com.datadog.android.sessionreplay.internal.recorder.resources.ImageWorkExecutor
import com.datadog.android.sessionreplay.internal.recorder.resources.MD5HashGenerator
import com.datadog.android.sessionreplay.internal.recorder.resources.PendingImageRequests
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceDrawableKeyGenerator
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceItemCreationHandler
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceResolver
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourcesLRUCache
import com.datadog.android.sessionreplay.internal.utils.DrawableUtils
import com.datadog.android.sessionreplay.internal.utils.MiscUtils
import com.datadog.android.sessionreplay.internal.utils.PathUtils
import com.datadog.android.sessionreplay.internal.utils.RumContextProvider
import com.datadog.android.sessionreplay.internal.utils.SessionReplayRumContext
import com.datadog.android.sessionreplay.model.MobileSegment
import com.datadog.android.sessionreplay.recorder.MappingContext
import com.datadog.android.sessionreplay.recorder.OptionSelectorDetector
import com.datadog.android.sessionreplay.recorder.SystemInformation
import com.datadog.android.sessionreplay.recorder.mapper.WireframeMapper
import com.datadog.android.sessionreplay.recorder.resources.DrawableCopier
import com.datadog.android.sessionreplay.recorder.wrappers.BitmapWrapper
import com.datadog.android.sessionreplay.utils.AsyncJobStatusCallback
import com.datadog.android.sessionreplay.utils.GlobalBounds
import com.datadog.android.sessionreplay.utils.ViewBoundsResolver
import com.datadog.android.sessionreplay.utils.ViewIdentifierResolver
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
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
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@Extensions(ExtendWith(MockitoExtension::class), ExtendWith(ForgeExtension::class))
@MockitoSettings(strictness = Strictness.LENIENT)
internal class LegacyProgressTest {
    @Mock
    lateinit var mockLogger: InternalLogger

    @Mock
    lateinit var mockContext: Context

    @StringForgery(regex = UUID_PATTERN)
    lateinit var fakeApplicationId: String

    @StringForgery(regex = UUID_PATTERN)
    lateinit var fakeSessionId: String

    @StringForgery(regex = UUID_PATTERN)
    lateinit var fakeViewId: String

    @AfterEach
    fun releaseInlineMockState() {
        Mockito.framework().clearInlineMocks()
    }

    @Test
    fun `M resolve stable overload and become idle W onDraw { bitmap drawable and unkeyed path }`() {
        // Given
        val tested = Scenario(1025)

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertEncodedOnce()
    }

    @Test
    fun `M reach the valid tail W onDraw { failed fixed-order prefix }`() {
        // Given
        val tested = Scenario(65, failures = 64)

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle(failedCount = 64)
        tested.assertEncodedOnce()
    }

    @Test
    fun `M finish a finite failed pass W onDraw { all batches fail }`() {
        // Given
        val tested = Scenario(201, failures = Int.MAX_VALUE)

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle(failedCount = 201)
        tested.assertEncodedOnce()
    }

    @Test
    fun `M recover an expired snapshot W onDraw { results complete after the queue deadline }`() {
        // Given
        val tested = Scenario(65, workerStallNs = 1100 * MS)

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertEncodedOnce()
    }

    @Test
    fun `M recover after a fresh draw W onDraw { prior encoding failed }`() {
        // Given
        val tested = Scenario(65, failures = 64)
        tested.startAndDrain()
        tested.assertResolvedAndIdle(failedCount = 64)

        // When
        tested.drawAndDrain()

        // Then
        tested.assertResolvedAndIdle()
    }

    @Test
    fun `M stop without a capture restart W cancelPendingCapture { encodings complete late }`() {
        // Given
        val tested = Scenario(65, workerStallNs = 1100 * MS)
        tested.loop.schedule(100 * MS) { tested.stop() }

        // When
        tested.startAndDrain()

        // Then
        tested.assertStoppedAndIdle()
        tested.assertNoEncodings()
    }

    @Test
    fun `M share capacity and become idle W onDraw { another owner fills every slot }`() {
        // Given
        val fakeLoop = ReplayTestScheduler()
        val fakeWorker = ReplayImageWorker(fakeLoop, 0)
        val shared = ImageWorkExecutor(fakeWorker)
        val first = Scenario(64, loop = fakeLoop, worker = fakeWorker, executor = shared)
        val second = Scenario(65, loop = fakeLoop, worker = fakeWorker, executor = shared)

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
    fun `M invalidate remembered IDs W captureNow { explicit request after quiet completion }`() {
        // Given
        val tested = Scenario(65)
        tested.startAndDrain()
        tested.assertResolvedAndIdle()

        // When
        tested.captureAndDrain()

        // Then
        tested.assertResolvedAndIdle()
    }

    @Test
    fun `M apply privacy before reusing IDs W onDraw { privacy changes during the quiet pass }`() {
        // Given
        val tested = Scenario(65)
        tested.loop.schedule(100 * MS) { tested.mask() }

        // When
        tested.startAndDrain()

        // Then
        tested.assertMaskedAndIdle()
    }

    @Test
    fun `M keep progress finite across redraw cycles W onDraw { job capacity plus one }`() {
        // Given
        val tested = Scenario(65)
        tested.startAndDrain()

        // When
        repeat(3) { tested.drawAndDrain(); tested.assertResolvedAndIdle() }

        // Then
        tested.assertResolvedAndIdle()
    }

    @Test
    fun `M keep slow completions reusable W onDraw { partial capacity returns between retries }`() {
        // Given
        val tested = Scenario(65, workerStepNs = 20 * MS)

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertEncodedOnce()
    }

    @Test
    fun `M cancel obsolete work and resolve fresh content W onDraw { expired pass replaced }`() {
        // Given
        val tested = Scenario(65, workerStepNs = 20 * MS)
        tested.loop.schedule(1100 * MS) { tested.freshDraw() }

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertObsoleteWorkCancelled()
    }

    @ParameterizedTest
    @CsvSource("false,100", "true,50")
    fun `M retain image retries across budget denial W onDraw { original and adaptive quotas }`(
        fakeAdaptive: Boolean,
        fakeBudgetMs: Long
    ) {
        // Given
        val tested = Scenario(
            65,
            adaptive = fakeAdaptive,
            dynamicOptimization = true,
            captureCostNs = 2 * fakeBudgetMs * MS
        )

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertEncodedOnce()
        tested.assertBudgetRecovery()
    }

    @Test
    fun `M stop a dispatched image retry W cancelPendingCapture { request awaits UI cadence }`() {
        // Given
        val tested = Scenario(65)
        tested.loop.schedule(100 * MS) { tested.stop() }

        // When
        tested.startAndDrain()

        // Then
        tested.assertStoppedAndIdle()
    }

    @Test
    fun `M resume with fresh resources W onDraw { old owner stopped while worker is stalled }`() {
        // Given
        val tested = Scenario(65, workerStallNs = 1100 * MS)
        tested.loop.schedule(100 * MS) { tested.stop() }
        tested.loop.schedule(200 * MS) { tested.resumeFresh() }

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertOnlyFreshEncodings()
    }

    @ParameterizedTest
    @CsvSource("false,100", "true,50")
    fun `M keep image progress W onDraw { external draw replaces retry before budget denial }`(
        fakeAdaptive: Boolean,
        fakeBudgetMs: Long
    ) {
        // Given
        val tested = Scenario(
            65,
            adaptive = fakeAdaptive,
            dynamicOptimization = true,
            captureCostNs = 2 * fakeBudgetMs * MS
        )
        tested.loop.schedule((100 + 2 * fakeBudgetMs) * MS) { tested.start() }

        // When
        tested.startAndDrain()

        // Then
        tested.assertQuiescent()
        tested.assertResolvedAndIdle()
    }

    @Test
    fun `M refresh expired prefix W onDraw { retention ends between image batches }`() {
        // Given
        val tested = Scenario(65)
        tested.loop.schedule(128 * MS + MS / 2) { tested.expireResources() }

        // When
        tested.startAndDrain()

        // Then
        tested.assertQuiescent()
        tested.assertResolvedAndIdle()
    }

    @Test
    fun `M bound downstream writes and become idle W onDraw { context and persistence are stalled }`() {
        // Given
        val tested = Scenario(1025, resourceContextDelayNs = 1000 * MS, resourcePersistenceDelayNs = 1000 * MS)

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertEncodedOnce()
        tested.assertResourceWrites(1025)
    }

    @Test
    fun `M reach the tail and become idle W onDraw { downstream writes fail }`() {
        // Given
        val tested = Scenario(65, failedResourceWrites = 64)

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle(failedCount = 64)
        tested.assertEncodedOnce()
        tested.assertResourceWrites(1)
    }

    @Test
    fun `M bound encoded bytes and become idle W onDraw { byte-limited resources and persistence stalled }`() {
        // Given
        val loop = ReplayTestScheduler()
        val worker = ReplayImageWorker(loop, 0)
        val executor = ImageWorkExecutor(worker, maxEncodedBytes = 256L * 1024, maxResourceBytes = 128L * 1024)
        val tested = Scenario(
            65,
            resourcePersistenceDelayNs = 2000 * MS,
            encodedResourceBytes = 64 * 1024,
            loop = loop,
            worker = worker,
            executor = executor
        )

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertEncodedOnce(parked = true)
        tested.assertResourceWrites(65)
    }

    @Test
    fun `M refresh expired storage membership and become idle W onDraw { pending storage batch }`() {
        // Given
        val loop = ReplayTestScheduler()
        val tested = Scenario(65, resourcePersistenceDelayNs = 2000 * MS, loop = loop)
        loop.schedule(2070 * MS) { tested.expireResources() }

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertResourceWrites(65)
    }

    @Test
    fun `M resolve fresh images W onDraw { another owner cancels a full physical queue }`() {
        // Given
        val delegate = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, LinkedBlockingDeque<Runnable>(64))
        val shared = ImageWorkExecutor(delegate)
        val oldOwner = shared.owner()
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val registered = CountDownLatch(1)
        val tested = Scenario(32, executor = shared, onRegistered = { registered.countDown() })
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

        // Then
        tested.assertQuiescent()
        tested.assertResolvedAndIdle()
    }

    @ParameterizedTest
    @ValueSource(ints = [65, 1025])
    fun `M drain mixed resources and become idle W onDraw { custom backlog and quiet screen }`(customCount: Int) {
        // Given
        val tested = Scenario(65, resourceContextDelayNs = 2000 * MS)
        tested.enqueueCustomResources(customCount)

        // When
        tested.startAndDrain()

        // Then
        tested.assertResolvedAndIdle()
        tested.assertResourceWrites(65 + customCount)
        tested.assertEncodedOnce()
    }

    @Test
    fun `M retain final snapshot W onDraw { custom resource head waits beyond event expiry }`() {
        // Given
        val tested = Scenario(1, resourceContextDelayNs = 2000 * MS)
        tested.enqueueCustomResources(65)

        // When
        tested.startAndDrain()

        // Then
        tested.assertQuiescent()
        tested.assertResolvedAndIdle()
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 65])
    fun `M resolve compatibility image batches W requestCapture { delayed storage and quiet screen }`(count: Int) {
        // Given
        val tested = Scenario(count, resourceContextDelayNs = 2000 * MS, compositionCompatibility = true)

        // When
        tested.startAndDrain()

        // Then
        tested.assertCompatibilityResolvedAndIdle()
        tested.assertEncodedOnce()
    }

    @ParameterizedTest
    @ValueSource(ints = [65, 1025])
    fun `M resolve on time compatibility tail W requestCapture { successful slots return before deadline }`(
        count: Int
    ) {
        // Given
        val tested = Scenario(count, resourceContextDelayNs = MS, compositionCompatibility = true)

        // When
        tested.startAndDrain()

        // Then
        tested.assertCompatibilityResolvedAndIdle()
        tested.assertEncodedOnce()
    }

    @ParameterizedTest
    @ValueSource(ints = [64, 201])
    fun `M finish compatibility failures W requestCapture { fixed order prefix or all inputs fail }`(failures: Int) {
        // Given
        val count = if (failures == 64) 65 else 201
        val tested = Scenario(count, failures = failures, compositionCompatibility = true)

        // When
        tested.startAndDrain()

        // Then
        tested.assertCompatibilityResolvedAndIdle(failedCount = failures)
        tested.assertEncodedOnce()
    }

    @Test
    fun `M cancel compatibility work W stop { stopped before worker wakes }`() {
        // Given
        val tested = Scenario(65, workerStallNs = 1100 * MS, compositionCompatibility = true)
        tested.loop.schedule(100 * MS) { tested.stop() }

        // When
        tested.startAndDrain()

        // Then
        tested.assertStoppedAndIdle()
        tested.assertNoEncodings()
    }

    @Test
    fun `M start a fresh compatibility pass W resumeFresh { old work completes after stop }`() {
        // Given
        val tested = Scenario(65, workerStallNs = 1100 * MS, compositionCompatibility = true)
        tested.loop.schedule(100 * MS) { tested.stop() }
        tested.loop.schedule(200 * MS) { tested.resumeFresh() }

        // When
        tested.startAndDrain()

        // Then
        tested.assertCompatibilityResolvedAndIdle()
        tested.assertOnlyFreshEncodings()
    }

    private inner class Scenario(
        private val count: Int,
        private var failures: Int = 0,
        private val adaptive: Boolean = false,
        private val captureCostNs: Long = 0,
        private val dynamicOptimization: Boolean = false,
        workerStallNs: Long = 0,
        workerStepNs: Long = MS,
        resourceContextDelayNs: Long = 0,
        resourcePersistenceDelayNs: Long = 0,
        failedResourceWrites: Int = 0,
        encodedResourceBytes: Int = ResourceWriteFixture.ENCODED_BYTES,
        val loop: ReplayTestScheduler = ReplayTestScheduler(),
        private val worker: ReplayImageWorker = ReplayImageWorker(loop, workerStallNs, workerStepNs),
        executor: ImageWorkExecutor = ImageWorkExecutor(worker),
        onRegistered: () -> Unit = {},
        private val compositionCompatibility: Boolean = false
    ) {
        private val contentIds = IdentityHashMap<Bitmap, Int>()
        private val paths = IdentityHashMap<Path, Int>()
        private val applicationDrawables = mutableMapOf<Int, BitmapDrawable>()
        private val attempts = mutableMapOf<Int, Int>()
        private val recycled = mutableSetOf<Int>()
        private val registered = mutableMapOf<Int, String>()
        private val sourceBitmaps = mutableMapOf<Int, Bitmap>()
        private val storedResources = if (resourceContextDelayNs > 0 || resourcePersistenceDelayNs > 0 ||
            failedResourceWrites > 0
        ) {
            ResourceWriteFixture(
                loop,
                mockLogger,
                executor,
                resourceContextDelayNs,
                resourcePersistenceDelayNs,
                failedResourceWrites
            ) {
                    id,
                    resourceId
                ->
                registered[id] = resourceId
            }
        } else {
            null
        }
        private val handler: Handler = mock()
        private val handlerCallbacks = IdentityHashMap<Runnable, MutableList<() -> Unit>>()
        private val root: View = mock()
        private val clock: TimeProvider = mock()
        private val sdk: FeatureSdkCore = mock()
        private val processor: RecordedDataProcessor = mock()
        private val compression: ImageCompression = mock()
        private val pathRasterizer: PathUtils = mock()
        private val viewIds: ViewIdentifierResolver = mock()
        private var listener: WindowsOnDrawListener
        private val listenerFactory: () -> WindowsOnDrawListener
        private val queue: RecordedDataQueueHandler
        private var latest: SnapshotRecordedDataQueueItem? = null
        private var latestCompatibility: CapturedFullSnapshot? = null
        private lateinit var compatibilityCapture: SnapshotCaptureOrchestrator
        private lateinit var imageHelper: DefaultImageWireframeHelper
        private lateinit var imageResolver: ResourceResolver
        private var captures = 0
        private var deliveredLegacySnapshots = 0
        private val captureStarts = mutableListOf<Long>()
        private var contentOffset = 0
        private var masked = false

        init {
            whenever(clock.getDeviceElapsedTimeNanos()) doAnswer { loop.nowNs }
            whenever(clock.getDeviceTimestampMillis()) doAnswer { loop.nowNs / MS }
            whenever(sdk.timeProvider) doReturn clock
            whenever(sdk.internalLogger) doReturn mockLogger
            whenever(handler.post(any())) doAnswer {
                postHandlerCallback(it.getArgument(0), 0)
            }
            whenever(handler.postDelayed(any(), any())) doAnswer {
                postHandlerCallback(it.getArgument(0), it.getArgument<Long>(1) * MS)
            }
            whenever(handler.removeCallbacksAndMessages(null)) doAnswer
                { loop.cancel(handler); handlerCallbacks.clear() }
            whenever(handler.removeCallbacks(any())) doAnswer {
                handlerCallbacks.remove(it.getArgument<Runnable>(0))?.forEach { cancel -> cancel() }
            }
            val resources = mock<Resources> { on { displayMetrics } doReturn DisplayMetrics().apply { density = 1f } }
            whenever(root.context) doReturn mockContext
            whenever(root.resources) doReturn resources
            whenever(resources.configuration) doReturn Configuration()
            whenever(root.width) doReturn 2
            whenever(root.height) doReturn 2
            whenever(root.isShown) doReturn true
            whenever(root.getTag(R.id.datadog_image_privacy)) doAnswer {
                if (masked) ImagePrivacy.MASK_ALL.name else null
            }
            whenever(viewIds.resolveChildUniqueIdentifier(any(), any())) doAnswer {
                it.getArgument<String>(1).removePrefix("image").toLong()
            }
            whenever(pathRasterizer.convertPathToBitmap(any(), any(), any(), any(), any())) doAnswer {
                bitmap(checkNotNull(paths[it.getArgument<Path>(0)]))
            }
            whenever(compression.compressBitmap(any())) doAnswer {
                val id = checkNotNull(contentIds[it.getArgument<Bitmap>(0)])
                attempts[id] = (attempts[id] ?: 0) + 1
                if (failures > 0) {
                    failures--
                    byteArrayOf()
                } else {
                    val content = id.toString()
                    (if (storedResources == null) content else content.padEnd(encodedResourceBytes, ' '))
                        .toByteArray()
                }
            }
            val rum = SessionReplayRumContext(fakeApplicationId, fakeSessionId, fakeViewId)
            val rumProvider = object : RumContextProvider {
                override fun getRumContext(): SessionReplayRumContext = rum
            }
            queue = RecordedDataQueueHandler(
                processor,
                RumContextDataHandler(rumProvider, clock, mockLogger),
                mockLogger,
                if (storedResources == null) {
                    InlineExecutor()
                } else {
                    mock {
                        on { execute(any()) } doAnswer { call ->
                            val task = call.getArgument<Runnable>(0)
                            loop.schedule(0) { task.run() }
                            null
                        }
                    }
                },
                ConcurrentLinkedQueue(),
                clock,
                telemetrySampleRate = 0f
            )
            whenever(processor.tryProcessResources(any(), any())) doAnswer {
                checkNotNull(storedResources).processQueuedResource(it.getArgument(0), it.getArgument(1))
            }
            whenever(processor.processScreenSnapshots(any())) doAnswer {
                latest = it.getArgument(0); deliveredLegacySnapshots++; Unit
            }
            val caches =
                BitmapCachesManager(ResourcesLRUCache(), BitmapPool(), mockLogger, ResourceDrawableKeyGenerator())
            val sdkVersion = mock<BuildSdkVersionProvider> { on { isAtLeastO } doReturn true }
            val platformBitmaps = mock<BitmapWrapper> {
                on { createScaledBitmap(any(), any(), any(), any()) } doAnswer { it.getArgument<Bitmap>(0) }
            }
            val resolver = ResourceResolver(
                mockContext, caches, pathRasterizer, executor,
                DrawableUtils(
                    mockLogger,
                    caches,
                    platformBitmaps
                ),
                compression,
                mockLogger, MD5HashGenerator(mockLogger), queue,
                pendingImageRequests = PendingImageRequests(mockLogger, sdkVersion),
                buildSdkVersionProvider = sdkVersion,
                resourceItemCreationHandler = ResourceItemCreationHandler(
                    queue,
                    registerResource = { id, bytes, result ->
                        val storage = storedResources
                        if (storage == null) {
                            registered[String(bytes).toInt()] = id
                            result(true)
                            onRegistered()
                        } else {
                            storage.register(id, bytes, result)
                        }
                    },
                    resourceIdIsCurrent = { storedResources?.isCurrent(it) ?: (it in registered.values) }
                ),
                resourceIdIsCurrent = { storedResources?.isCurrent(it) ?: (it in registered.values) }
            )
            imageResolver = resolver
            val viewUtils = ViewUtilsInternal()
            val helper = DefaultImageWireframeHelper(mockLogger, resolver, viewIds, viewUtils, ImageTypeResolver())
            imageHelper = helper
            val mapper = object : WireframeMapper<View> {
                override fun map(
                    view: View,
                    mappingContext: MappingContext,
                    asyncJobStatusCallback: AsyncJobStatusCallback,
                    internalLogger: InternalLogger
                ): List<MobileSegment.Wireframe> {
                    captures++
                    captureStarts.add(loop.nowNs)
                    return List(count) { index ->
                        val id = index.toLong()
                        val bounds = GlobalBounds(index.toLong() * 2, 0, 2, 2)
                        when (index % 3) {
                            0 -> helper.createImageWireframeByBitmap(
                                id, bounds, sourceBitmap(index + contentOffset), 1f, false,
                                mappingContext.imagePrivacy, asyncJobStatusCallback, null, null, null
                            )
                            1 -> helper.createImageWireframeByPath(
                                id, bounds, path(index + contentOffset), 0, 1, 2, 2, 1f,
                                false, mappingContext.imagePrivacy, asyncJobStatusCallback, null, null, null, null
                            )
                            else -> checkNotNull(
                                helper.createImageWireframeByDrawable(
                                    root, mappingContext.imagePrivacy,
                                    index, index * 2L, 0, 2, 2, false, drawable(index + contentOffset),
                                    object : DrawableCopier {
                                        override fun copy(
                                            originalDrawable: Drawable,
                                            resources: Resources
                                        ): Drawable = originalDrawable
                                    },
                                    asyncJobStatusCallback, null, null, null, "image", null
                                )
                            )
                        }
                    }.also { loop.elapse(captureCostNs) }
                }
            }
            val producer = SnapshotProducer(
                helper,
                TreeViewTraversal(
                    listOf(MapperTypeWrapper(View::class.java, mapper)),
                    mapper,
                    HiddenViewMapper(viewIds, mock<ViewBoundsResolver>()),
                    mapper,
                    viewUtils,
                    mockLogger
                ),
                object : OptionSelectorDetector {
                    override fun isOptionSelector(view: android.view.ViewGroup): Boolean = false
                },
                TouchPrivacyManager(TouchPrivacy.SHOW),
                mockLogger
            )
            val system = SystemInformation(GlobalBounds(0, 0, 1080, 2048), screenDensity = 1f)
            val misc = mock<MiscUtils> { on { resolveSystemInformation(mockContext) } doReturn system }
            listenerFactory = {
                WindowsOnDrawListener(
                    listOf(root), queue, producer, TextAndInputPrivacy.MASK_SENSITIVE_INPUTS,
                    ImagePrivacy.MASK_NONE, misc, sdk, dynamicOptimization, adaptive,
                    TouchPrivacyManager(
                        TouchPrivacy.SHOW
                    ),
                    Debouncer(
                        handler,
                        sdkCore = sdk,
                        dynamicOptimizationEnabled = dynamicOptimization,
                        adaptiveCaptureSchedulingEnabled = adaptive
                    ),
                    0f, rumProvider
                )
            }
            if (compositionCompatibility) {
                val identityFactory = DefaultCapturedIdentityFactory(RumViewIdentityScope(fakeViewId))
                val owner = identityFactory.view(identityFactory.window("compat-window"), "compat-owner")
                val adapter = LegacyCapturedViewMapper(
                    mapper,
                    emptyList(),
                    mapper,
                    helper,
                    TouchPrivacyManager(TouchPrivacy.SHOW),
                    object : OptionSelectorDetector {
                        override fun isOptionSelector(view: android.view.ViewGroup): Boolean = false
                    },
                    mockLogger,
                    collectTouchPrivacy = false
                )
                val retry = RecaptureTrigger { compatibilityCapture.requestRecapture() }
                compatibilityCapture = SnapshotCaptureOrchestrator(
                    producer = ImageProgressSnapshotProducer(
                        CapturedSnapshotProducer { generation ->
                            val mappings = mutableListOf<PendingViewMapping>()
                            val bounds = CapturedBounds(0, 0, 1080, 2048)
                            val data = adapter.capture(
                                root,
                                CapturedMappingContext(
                                    identityFactory,
                                    owner,
                                    1f,
                                    bounds,
                                    imagePrivacy = ImagePrivacy.MASK_NONE,
                                    textAndInputPrivacy = TextAndInputPrivacy.MASK_SENSITIVE_INPUTS,
                                    pendingMappingSink = { mappings.add(it) },
                                    shouldContinue = { generation.shouldContinue() }
                                )
                            )
                            CapturedNativeSnapshot(
                                loop.nowNs,
                                identityFactory.scope,
                                listOf(
                                    CapturedNativeWindow(
                                        1f,
                                        listOf(
                                            CapturedNativeView(owner, -1, bounds, 1.0, data, false, null, null)
                                        ),
                                        pendingMappings = mappings
                                    )
                                ),
                                CapturedViewportSize(1080, 2048),
                                identityFactory = identityFactory
                            )
                        },
                        helper,
                        loop,
                        retry
                    ),
                    processor = ChainedCapturedSnapshotProcessor(
                        ExecutorCapturedSnapshotProcessor(
                            Executor { command -> loop.schedule(0) { command.run() } },
                            mockLogger,
                            recaptureTrigger = retry
                        ),
                        PixelFallbackSnapshotProcessor(
                            resolver,
                            null,
                            mockLogger,
                            loop,
                            retry,
                            InFlightDetections(loop, loop),
                            DetectionAdmission(loop, retry)
                        )
                    ),
                    consumer = CompletedSnapshotConsumer {
                        if (it.generation.tryAccept()) latestCompatibility = it.snapshot
                    },
                    timeProvider = loop,
                    captureScheduler = loop,
                    expiryScheduler = loop,
                    mainThreadExecutor = CaptureMainThreadExecutor { it(); CancellableCaptureWork.NONE }
                )
                compatibilityCapture.start()
            }
            listener = listenerFactory()
        }

        fun start() {
            if (compositionCompatibility) compatibilityCapture.requestCapture() else listener.onDraw()
        }

        fun assertCompatibilityResolvedAndIdle(failedCount: Int = 0) {
            println(
                "compat inputs=$count captures=$captures registered=${registered.size} snapshot=${latestCompatibility != null} events=${loop.executed}"
            )
            val snapshot = checkNotNull(latestCompatibility)
            assertThat(snapshot.wireframes).hasSize(count)
            assertThat(snapshot.wireframes.filterIsInstance<CapturedWireframe.Pixel>()).hasSize(count - failedCount)
                .allMatch {
                    val resource = it.resource
                    resource is PixelResource.Resolved && resource.resourceId in registered.values
                }
            assertIdle()
        }

        fun enqueueCustomResources(count: Int) { checkNotNull(storedResources).enqueueCustomOn(queue, count) }

        fun assertResourceWrites(expectedCount: Int) {
            checkNotNull(storedResources).assertBoundedAndIdle(expectedCount)
        }

        fun expireResources() {
            registered.clear()
            storedResources?.expireWindow()
        }

        fun assertQuiescent() { assertIdle() }

        fun startAndDrain() {
            start(); loop.drain()
            println(
                "legacy inputs=$count captures=$captures encodings=${attempts.values.sum()} " +
                    "peak=${worker.peakPending} registered=${registered.size} snapshots=$deliveredLegacySnapshots events=${loop.executed}"
            )
        }

        fun resumeFresh() {
            contentOffset += count
            if (compositionCompatibility) {
                imageResolver.resumeImageWork()
                compatibilityCapture.start()
                compatibilityCapture.requestCapture()
            } else {
                listener = listenerFactory()
                listener.onDraw()
            }
        }

        fun assertOnlyFreshEncodings() {
            assertThat(attempts).isEqualTo((count until 2 * count).associateWith { 1 })
        }

        fun freshDraw() { contentOffset += count; listener.onDraw() }

        fun drawAndDrain() { freshDraw(); loop.drain() }

        fun captureAndDrain() { contentOffset += count; listener.captureNow(); loop.drain() }

        fun mask() { masked = true }

        fun assertMaskedAndIdle() {
            assertThat(checkNotNull(latest).nodes.flatMap { it.wireframes }).hasSize(count)
                .allMatch { it is MobileSegment.Wireframe.PlaceholderWireframe }
            assertIdle()
        }

        fun stop() {
            if (compositionCompatibility) {
                imageHelper.stopImageSnapshots()
                imageResolver.stopImageWork()
                compatibilityCapture.stop()
            } else {
                listener.cancelPendingCapture()
            }
        }

        fun assertResolvedAndIdle(failedCount: Int = 0) {
            val images = checkNotNull(latest).nodes.flatMap { it.wireframes }
                .filterIsInstance<MobileSegment.Wireframe.ImageWireframe>()
            assertThat(images).hasSize(count)
            assertThat(images.count { it.resourceId != null }).isEqualTo(count - failedCount)
            images.filter { it.resourceId != null }.forEach { image ->
                assertThat(image.resourceId).isEqualTo(registered[image.id.toInt() + contentOffset])
            }
            assertIdle()
        }

        fun assertEncodedOnce(parked: Boolean = false) {
            assertThat(attempts).isEqualTo((0 until count).associateWith { 1 })
            if (parked) {
                assertThat(worker.submitted).isBetween(count, count * 2)
            } else {
                assertThat(worker.submitted).isEqualTo(count)
            }
        }

        fun assertObsoleteWorkCancelled() {
            val cancelled = (0 until count).filter { it % 3 == 0 && it !in attempts }
            assertThat(cancelled).isNotEmpty()
            assertThat(recycled).containsAll(cancelled)
            assertThat((count until 2 * count).associateWith { attempts[it] }).isEqualTo(
                (count until 2 * count).associateWith { 1 }
            )
        }

        fun assertBudgetRecovery() {
            assertThat(captureStarts).hasSize(2)
            assertThat(captureStarts[1] - captureStarts[0]).isGreaterThanOrEqualTo(1000 * MS)
        }

        fun assertNoEncodings() { assertThat(attempts).isEmpty() }

        fun assertStoppedAndIdle() { assertThat(captures).isEqualTo(1); assertIdle() }

        private fun assertIdle() {
            assertThat(worker.peakPending).isLessThanOrEqualTo(64)
            assertThat(worker.pending).isZero()
            assertThat(queue.recordedDataQueue).isEmpty()
            val completed = captures
            loop.drain()
            assertThat(captures).isEqualTo(completed)
            assertThat(loop.pending).isZero()
        }

        private fun postHandlerCallback(task: Runnable, delayNs: Long): Boolean {
            val work = loop.enqueue(delayNs, handler) { task.run() }
            handlerCallbacks.getOrPut(task) { mutableListOf() }.add { work.cancel() }
            return true
        }

        private fun path(id: Int): Path = mock<Path>().also { paths[it] = id }

        private fun drawable(id: Int): BitmapDrawable = applicationDrawables.getOrPut(id) {
            val pixels = bitmap(id)
            mock<BitmapDrawable> {
                on { bitmap } doReturn pixels
                on { callback } doReturn root
            }
        }

        private fun bitmap(id: Int): Bitmap = mock<Bitmap> {
            on { width } doReturn 2
            on { height } doReturn 2
            on { config } doReturn Bitmap.Config.ARGB_8888
            on { hasAlpha() } doReturn true
        }.also {
            contentIds[it] = id
            whenever(it.recycle()) doAnswer { recycled.add(id); Unit }
            whenever(it.copy(Bitmap.Config.ARGB_8888, false)) doAnswer { bitmap(id) }
        }

        private fun sourceBitmap(id: Int): Bitmap = if (storedResources == null) {
            bitmap(id)
        } else {
            sourceBitmaps.getOrPut(id) { bitmap(id) }
        }
    }

    private class InlineExecutor : AbstractExecutorService() {
        private var stopped = false
        override fun execute(command: Runnable) { command.run() }
        override fun shutdown() { stopped = true }
        override fun shutdownNow(): List<Runnable> { shutdown(); return emptyList() }
        override fun isShutdown(): Boolean = stopped
        override fun isTerminated(): Boolean = stopped
        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = stopped
    }

    private companion object {
        const val MS = 1_000_000L
        const val UUID_PATTERN = "[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"
    }
}
