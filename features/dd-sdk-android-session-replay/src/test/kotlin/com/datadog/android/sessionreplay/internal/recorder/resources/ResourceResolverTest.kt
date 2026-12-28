/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.ScaleDrawable
import android.graphics.drawable.StateListDrawable
import android.util.DisplayMetrics
import android.view.View
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.async.RecordedDataQueueHandler
import com.datadog.android.sessionreplay.internal.utils.DrawableUtils
import com.datadog.android.sessionreplay.internal.utils.PathUtils
import com.datadog.android.sessionreplay.recorder.resources.DefaultDrawableCopier
import com.datadog.android.sessionreplay.recorder.resources.DrawableCopier
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.Mockito.mockingDetails
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class ResourceResolverTest {
    private lateinit var testedResourceResolver: ResourceResolver

    @Mock
    lateinit var mockDrawableUtils: DrawableUtils

    @Mock
    lateinit var mockWebPImageCompression: ImageCompression

    @Mock
    lateinit var mockLogger: InternalLogger

    @Mock
    lateinit var mockApplicationContext: Context

    @Mock
    lateinit var mockMD5HashGenerator: MD5HashGenerator

    @Mock
    lateinit var mockSerializerCallback: ResourceResolverCallback

    @Mock
    lateinit var mockRecordedDataQueueHandler: RecordedDataQueueHandler

    @Mock
    lateinit var mockExecutorService: ExecutorService

    @Mock lateinit var mockImageWorkExecutor: ImageWorkExecutor

    @Mock lateinit var mockImageWorkOwner: ImageWorkExecutor.Owner

    @Mock lateinit var mockImageReservation: ImageWorkExecutor.Reservation

    @Mock
    lateinit var mockDisplayMetrics: DisplayMetrics

    @Mock
    lateinit var mockDrawable: Drawable

    @Mock
    lateinit var mockDrawableCopier: DrawableCopier

    @Mock
    lateinit var mockBitmap: Bitmap

    @Mock
    lateinit var mockBitmapCachesManager: BitmapCachesManager

    @Mock
    lateinit var mockBitmapDrawable: BitmapDrawable

    @Mock
    lateinit var mockPathUtils: PathUtils

    @Mock
    lateinit var mockResources: Resources

    @Mock
    lateinit var mockAlpha8BitmapConverter: BitmapConverter

    @Mock
    lateinit var mockAlpha8ResourceCache: Alpha8ResourceCache

    @Mock
    lateinit var mockPendingImageRequests: PendingImageRequests

    @Mock
    lateinit var mockImageRequest: PendingImageRequests.Request

    @Mock
    lateinit var mockResourceItemCreationHandler: ResourceItemCreationHandler

    @Mock
    lateinit var mockCopiedBitmap: Bitmap

    @Mock
    lateinit var mockBuildSdkVersionProvider: BuildSdkVersionProvider

    @Mock
    lateinit var mockReservationEstimator: ImageReservationEstimator

    @Mock
    lateinit var mockBitmapCopier: BitmapCopier

    @Mock
    lateinit var mockCapturedBitmap: CapturedBitmap

    @Mock
    lateinit var mockPath: Path

    @Mock
    lateinit var mockPathBitmap: Bitmap

    private lateinit var fakePathPixels: ByteArray

    @IntForgery
    var fakeStrokeColor: Int = 0

    @IntForgery(min = 1, max = 10)
    var fakeStrokeWidth: Int = 0

    @IntForgery(min = 1, max = 100)
    var fakePathWidth: Int = 0

    @IntForgery(min = 1, max = 100)
    var fakePathHeight: Int = 0

    private var fakeBitmapWidth: Int = 1

    private var fakeBitmapHeight: Int = 1

    private var fakeArgbByteCount: Long = 1L

    @StringForgery
    lateinit var fakeResourceKey: String

    @StringForgery
    lateinit var fakeResourceId: String

    private lateinit var fakeImageCompressionByteArray: ByteArray

    @BeforeEach
    fun setup(forge: Forge) {
        whenever(mockImageWorkExecutor.owner()).thenReturn(mockImageWorkOwner)
        whenever(mockImageWorkExecutor.isShutdown).thenAnswer { mockExecutorService.isShutdown }
        whenever(mockImageWorkOwner.reserve()).thenReturn(mockImageReservation)
        whenever(mockImageReservation.execute(any(), any())).thenAnswer { call ->
            val action = call.getArgument<() -> Unit>(0)
            val cancel = call.getArgument<() -> Unit>(1)
            if (mockExecutorService.isShutdown) {
                cancel()
                throw RejectedExecutionException()
            }
            var started = false
            var submitted = false
            try {
                mockExecutorService.execute(
                    Runnable {
                        started = true
                        action()
                    }
                )
                submitted = true
            } finally {
                if (!submitted && !started) cancel()
            }
        }
        whenever(mockResourceItemCreationHandler.queueItem(any(), any(), any())).thenAnswer {
            it.getArgument<(Boolean) -> Unit>(2)(true)
        }
        fakeImageCompressionByteArray = forge.aString().toByteArray()
        fakeBitmapWidth = forge.anInt(min = 1, max = 1000)
        fakeBitmapHeight = forge.anInt(min = 1, max = 1000)
        fakeArgbByteCount = forge.aLong(min = 1)

        // Small enough for the captures a test keeps in flight together to fit in the budget.
        val maxFakeReservedBytes = PendingImageRequests.MAX_PENDING_BYTES / 4
        val fakeBitmapReservedBytes = forge.aLong(min = 1, max = maxFakeReservedBytes)
        mockReservationEstimator.stub {
            on { argbBytes(any<Bitmap>()) } doReturn fakeArgbByteCount
            on { estimateBitmapBytes(any(), any(), any(), any()) } doReturn fakeBitmapReservedBytes
        }
        whenever(mockBitmapCopier.captureBitmap(any(), any(), any(), any())).thenReturn(mockCapturedBitmap)
        whenever(mockCapturedBitmap.prepare()).thenReturn(mockCopiedBitmap)

        whenever(mockDrawableCopier.copy(eq(mockBitmapDrawable), any())).thenReturn(mockBitmapDrawable)
        whenever(mockDrawableCopier.copy(eq(mockDrawable), any())).thenReturn(mockDrawable)
        whenever(mockBitmapCachesManager.generateResourceKeyFromDrawable(any())).thenReturn(fakeResourceKey)
        whenever(mockMD5HashGenerator.generate(any())).thenReturn(fakeResourceId)
        whenever(mockWebPImageCompression.compressBitmap(any())).thenReturn(fakeImageCompressionByteArray)
        whenever(
            mockDrawableUtils.createBitmapOfApproxSizeFromDrawable(
                drawable = any(),
                drawableWidth = any(),
                drawableHeight = any(),
                displayMetrics = any(),
                requestedSizeInBytes = anyOrNull(),
                config = anyOrNull(),
                bitmapCreationCallback = any()
            )
        ).then {
            (it.getArgument<ResourceResolver.BitmapCreationCallback>(6)).onReady(mockBitmap)
        }

        // executeSafe is an extension so we have to mock the internal execute function
        whenever(mockExecutorService.execute(any())).then {
            it.getArgument<Runnable>(0).run()
            null
        }

        whenever(mockBitmap.width).thenReturn(fakeBitmapWidth)
        whenever(mockBitmap.height).thenReturn(fakeBitmapHeight)
        whenever(mockBitmapDrawable.bitmap).thenReturn(mockBitmap)
        fakePathPixels = forge.aString(size = forge.anInt(min = 1, max = 64)).toByteArray()
        stubPathBitmap(mockPathBitmap, fakePathPixels)
        whenever(mockPathUtils.convertPathToBitmap(any(), any(), any(), any(), any())).thenReturn(mockPathBitmap)

        testedResourceResolver = createResourceResolver()
    }

    @Test
    fun `M use the same ThreadPoolExecutor W ResourceResolver() { two instances }`() {
        // When
        val instance1 = ResourceResolver(
            applicationContext = mockApplicationContext,
            recordedDataQueueHandler = mockRecordedDataQueueHandler,
            webPImageCompression = mockWebPImageCompression,
            drawableUtils = mockDrawableUtils,
            logger = mockLogger,
            pathUtils = mockPathUtils,
            md5HashGenerator = mockMD5HashGenerator,
            bitmapCachesManager = mockBitmapCachesManager
        )
        val instance2 = ResourceResolver(
            applicationContext = mockApplicationContext,
            recordedDataQueueHandler = mockRecordedDataQueueHandler,
            webPImageCompression = mockWebPImageCompression,
            drawableUtils = mockDrawableUtils,
            logger = mockLogger,
            pathUtils = mockPathUtils,
            md5HashGenerator = mockMD5HashGenerator,
            bitmapCachesManager = mockBitmapCachesManager
        )

        // Then
        assertThat(instance1.threadPoolExecutor).isEqualTo(
            instance2.threadPoolExecutor
        )
    }

    @Test
    fun `M register the bitmap caches W registerCallbacks()`() {
        // When
        testedResourceResolver.registerCallbacks()

        // Then
        verify(mockBitmapCachesManager).registerCallbacks(mockApplicationContext)
    }

    @Test
    fun `M unregister the bitmap caches W unregisterCallbacks()`() {
        // When
        testedResourceResolver.unregisterCallbacks()

        // Then
        verify(mockBitmapCachesManager).unregisterCallbacks(mockApplicationContext)
    }

    @Test
    fun `M not register the bitmap caches W resolveResourceIdFromBitmap() + resolveResourceIdFromDrawable()`() {
        // When
        resolveBitmap(mockSerializerCallback)
        resolveDrawable(mockSerializerCallback)

        // Then
        verify(mockBitmapCachesManager, never()).registerCallbacks(any())
    }

    // region drawable capture

    @Test
    fun `M get data from cache W resolveResourceIdFromDrawable() { cache hit with resourceId }`() {
        // Given
        whenever(mockBitmapCachesManager.getFromResourceCache(fakeResourceKey)).thenReturn(fakeResourceId)

        // When
        resolveDrawable(mockSerializerCallback)

        // Then
        verifyNoInteractions(mockDrawableUtils)
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M use cache key W resolveResourceIdFromDrawable() { cache hit, key provided }`(
        @StringForgery fakeCacheKey: String
    ) {
        // Given
        whenever(mockBitmapCachesManager.getFromResourceCache(fakeCacheKey)).thenReturn(fakeResourceId)

        // When
        resolveDrawable(mockSerializerCallback, customResourceIdCacheKey = fakeCacheKey)

        // Then
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M use cache key W resolveResourceIdFromDrawable() { cache miss, key provided }`(
        @StringForgery fakeCacheKey: String
    ) {
        // Given
        whenever(mockBitmapCachesManager.getFromResourceCache(fakeCacheKey)).thenReturn(null)

        // When
        resolveDrawable(mockSerializerCallback, customResourceIdCacheKey = fakeCacheKey)

        // Then
        verify(mockBitmapCachesManager).putInResourceCache(fakeCacheKey, fakeResourceId)
    }

    @Test
    fun `M use original drawable for cache write W resolveResourceIdFromDrawable() { cache miss }`(
        @Mock mockCopiedDrawable: Drawable
    ) {
        // Given
        whenever(mockDrawableCopier.copy(mockDrawable, mockResources)).thenReturn(mockCopiedDrawable)

        // When
        resolveDrawable(mockSerializerCallback)

        // Then
        verify(mockBitmapCachesManager, times(2)).generateResourceKeyFromDrawable(mockDrawable)
    }

    @Test
    fun `M use copy of the drawable for creating the bitmap W resolveResourceIdFromDrawable() { cache miss }`(
        @Mock mockCopiedDrawable: Drawable
    ) {
        // Given
        whenever(mockDrawableCopier.copy(mockDrawable, mockResources)).thenReturn(mockCopiedDrawable)

        // When
        resolveDrawable(mockSerializerCallback)

        // Then
        verifyDrawn(mockCopiedDrawable)
    }

    @Test
    fun `M only copy the drawable in work thread W resolveResourceIdFromDrawable()`() {
        // Given
        val tasks = captureTasks()

        // When
        resolveDrawable(mockSerializerCallback)
        val copiedBeforeTheTaskRan = mockingDetails(mockDrawableCopier).invocations.isNotEmpty()
        tasks.single().run()

        // Then
        assertThat(copiedBeforeTheTaskRan).isFalse()
        verify(mockDrawableCopier).copy(mockDrawable, mockResources)
    }

    @Test
    fun `M fail the capture W resolveResourceIdFromDrawable() { copier returns null }`() {
        // Given
        whenever(mockDrawableCopier.copy(mockDrawable, mockResources)).thenReturn(null)

        // When
        resolveDrawable(mockSerializerCallback)

        // Then
        verify(mockSerializerCallback).onFailure()
    }

    @Test
    fun `M fail the capture and report W resolveResourceIdFromDrawable() { copying throws }`(forge: Forge) {
        // Given
        val fakeError = forge.anElementFrom(IllegalStateException(), NullPointerException(), Exception())
        whenever(mockDrawableCopier.copy(mockDrawable, mockResources)).thenAnswer { throw fakeError }

        // When
        assertDoesNotThrow { resolveDrawable(mockSerializerCallback) }

        // Then
        verify(mockSerializerCallback).onFailure()
        mockLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            "Unable to copy a drawable for Session Replay",
            throwable = fakeError,
            onlyOnce = true
        )
    }

    @Test
    fun `M fail the capture and propagate W resolveResourceIdFromDrawable() { copying throws an error }`() {
        // Given
        val fakeError = StackOverflowError()
        whenever(mockDrawableCopier.copy(mockDrawable, mockResources)).thenThrow(fakeError)

        // When
        val actualError = assertThrows<StackOverflowError> { resolveDrawable(mockSerializerCallback) }

        // Then
        assertThat(actualError).isSameAs(fakeError)
        verify(mockSerializerCallback).onFailure()
    }

    @Test
    fun `M capture the drawable W resolveResourceIdFromDrawable() { child of a detached wrapper }`(
        @Mock mockWrapper: InsetDrawable
    ) {
        // Given
        whenever(mockDrawable.callback).thenReturn(mockWrapper)
        testedResourceResolver = createResourceResolver(drawableReferenceFactory = { WeakReference(null) })

        // When
        resolveDrawable(mockSerializerCallback)

        // Then
        verify(mockDrawableCopier).copy(mockDrawable, mockResources)
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M capture the drawable W resolveResourceIdFromDrawable() { callback other than a view }`(
        @Mock mockDrawableCallback: Drawable.Callback
    ) {
        // Given
        whenever(mockDrawable.callback).thenReturn(mockDrawableCallback)
        testedResourceResolver = createResourceResolver(drawableReferenceFactory = { WeakReference(null) })

        // When
        resolveDrawable(mockSerializerCallback)

        // Then
        verify(mockDrawableCopier).copy(mockDrawable, mockResources)
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M capture the drawable W resolveResourceIdFromDrawable() { wrapper callbacks in a loop }`(
        @Mock mockWrapper: InsetDrawable
    ) {
        // Given
        whenever(mockDrawable.callback).thenReturn(mockWrapper)
        whenever(mockWrapper.callback).thenReturn(mockWrapper)
        testedResourceResolver = createResourceResolver(drawableReferenceFactory = { WeakReference(null) })

        // When
        resolveDrawable(mockSerializerCallback)

        // Then
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M fail without copying W resolveResourceIdFromDrawable() { child of a view's wrapper released }`(
        @Mock mockWrapper: LayerDrawable,
        @Mock mockView: View
    ) {
        // Given
        whenever(mockDrawable.callback).thenReturn(mockWrapper)
        whenever(mockWrapper.callback).thenReturn(mockView)
        testedResourceResolver = createResourceResolver(drawableReferenceFactory = { WeakReference(null) })

        // When
        resolveDrawable(mockSerializerCallback)

        // Then
        verify(mockSerializerCallback).onFailure()
        verifyNoInteractions(mockDrawableCopier)
    }

    @Test
    fun `M fail without copying W resolveResourceIdFromDrawable() { attached drawable released before the task runs }`(
        @Mock mockView: View
    ) {
        // Given
        whenever(mockDrawable.callback).thenReturn(mockView)
        testedResourceResolver = createResourceResolver(drawableReferenceFactory = { WeakReference(null) })

        // When
        resolveDrawable(mockSerializerCallback)

        // Then
        verify(mockSerializerCallback).onFailure()
        verifyNoInteractions(mockDrawableCopier)
    }

    @Test
    fun `M capture the drawable W resolveResourceIdFromDrawable() { detached drawable }`() {
        // Given
        testedResourceResolver = createResourceResolver(drawableReferenceFactory = { WeakReference(null) })

        // When
        resolveDrawable(mockSerializerCallback)

        // Then
        verify(mockDrawableCopier).copy(mockDrawable, mockResources)
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M hold the drawable weakly and reserve nothing W resolveResourceIdFromDrawable() { attached to a view }`(
        @Mock mockView: View
    ) {
        // Given
        whenever(mockBitmapDrawable.callback).thenReturn(mockView)
        testedResourceResolver = createResourceResolver(pendingImageRequests = mockPendingImageRequests)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        verify(mockPendingImageRequests).start(
            eq(drawableRequestKey(drawable = mockBitmapDrawable, isAttached = true)),
            eq(0L),
            eq(emptySet()),
            eq(mockSerializerCallback),
            any()
        )
    }

    @Test
    fun `M reserve nothing W resolveResourceIdFromDrawable() { wrapper attached to a view }`(
        @Mock mockWrapper: ScaleDrawable,
        @Mock mockView: View,
        @Mock mockWrappedBitmap: Bitmap
    ) {
        // Given
        whenever(mockWrapper.callback).thenReturn(mockView)
        val stubWrappedDrawable = stubBitmapDrawable(mockWrappedBitmap)
        whenever(mockWrapper.drawable).thenReturn(stubWrappedDrawable)
        testedResourceResolver = createResourceResolver(pendingImageRequests = mockPendingImageRequests)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockWrapper)

        // Then
        verify(mockPendingImageRequests).start(
            eq(drawableRequestKey(drawable = mockWrapper, isAttached = true)),
            eq(0L),
            eq(emptySet()),
            eq(mockSerializerCallback),
            any()
        )
    }

    @Test
    fun `M hold the drawable and reserve its bitmap W resolveResourceIdFromDrawable() { detached bitmap drawable }`() {
        // Given
        testedResourceResolver = createResourceResolver(pendingImageRequests = mockPendingImageRequests)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        verify(mockPendingImageRequests).start(
            eq(drawableRequestKey(drawable = mockBitmapDrawable)),
            eq(0L),
            eq(setOf(mockBitmap)),
            eq(mockSerializerCallback),
            any()
        )
    }

    @Test
    fun `M reserve nothing W resolveResourceIdFromDrawable() { detached bitmap drawable, recycled bitmap }`() {
        // Given
        whenever(mockBitmap.isRecycled).thenReturn(true)
        testedResourceResolver = createResourceResolver(pendingImageRequests = mockPendingImageRequests)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        verify(mockPendingImageRequests).start(
            eq(drawableRequestKey(drawable = mockBitmapDrawable)),
            eq(0L),
            eq(emptySet()),
            eq(mockSerializerCallback),
            any()
        )
    }

    @Test
    fun `M reserve nothing W resolveResourceIdFromDrawable() { detached drawable without bitmaps }`() {
        // Given
        testedResourceResolver = createResourceResolver(pendingImageRequests = mockPendingImageRequests)

        // When
        resolveDrawable(mockSerializerCallback)

        // Then
        verify(mockPendingImageRequests).start(
            eq(drawableRequestKey()),
            eq(0L),
            eq(emptySet()),
            eq(mockSerializerCallback),
            any()
        )
    }

    @Test
    fun `M reserve the wrapped bitmap W resolveResourceIdFromDrawable() { detached wrapper }`(
        @Mock mockWrapper: ScaleDrawable,
        @Mock mockWrappedBitmap: Bitmap
    ) {
        // Given
        val stubWrappedDrawable = stubBitmapDrawable(mockWrappedBitmap)
        whenever(mockWrapper.drawable).thenReturn(stubWrappedDrawable)
        testedResourceResolver = createResourceResolver(pendingImageRequests = mockPendingImageRequests)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockWrapper)

        // Then
        verify(mockPendingImageRequests).start(
            eq(drawableRequestKey(drawable = mockWrapper)),
            eq(0L),
            eq(setOf(mockWrappedBitmap)),
            eq(mockSerializerCallback),
            any()
        )
    }

    @Test
    fun `M reserve the bitmap W resolveResourceIdFromDrawable() { detached wrappers nested deeply }`(
        @Mock mockBitmap: Bitmap,
        @IntForgery(min = 17, max = 100) fakeWrapperCount: Int
    ) {
        // Given
        var stubDrawable: Drawable = stubBitmapDrawable(mockBitmap)
        repeat(fakeWrapperCount) {
            val stubInnerDrawable = stubDrawable
            stubDrawable = mock<ScaleDrawable> { on { drawable } doReturn stubInnerDrawable }
        }
        testedResourceResolver = createResourceResolver(pendingImageRequests = mockPendingImageRequests)

        // When
        resolveDrawable(mockSerializerCallback, drawable = stubDrawable)

        // Then
        verify(mockPendingImageRequests).start(
            eq(drawableRequestKey(drawable = stubDrawable)),
            eq(0L),
            eq(setOf(mockBitmap)),
            eq(mockSerializerCallback),
            any()
        )
    }

    @Test
    fun `M reserve every layer's bitmap W resolveResourceIdFromDrawable() { detached layers }`(
        @Mock mockLayers: LayerDrawable,
        @Mock mockWrapper: ScaleDrawable,
        @Mock mockLayerBitmap: Bitmap,
        @Mock mockOtherLayerBitmap: Bitmap
    ) {
        // Given
        whenever(mockLayers.numberOfLayers).thenReturn(2)
        val stubLayerDrawable = stubBitmapDrawable(mockLayerBitmap)
        whenever(mockLayers.getDrawable(0)).thenReturn(stubLayerDrawable)
        whenever(mockLayers.getDrawable(1)).thenReturn(mockWrapper)
        val stubOtherLayerDrawable = stubBitmapDrawable(mockOtherLayerBitmap)
        whenever(mockWrapper.drawable).thenReturn(stubOtherLayerDrawable)
        testedResourceResolver = createResourceResolver(pendingImageRequests = mockPendingImageRequests)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockLayers)

        // Then
        verify(mockPendingImageRequests).start(
            eq(drawableRequestKey(drawable = mockLayers)),
            eq(0L),
            eq(setOf(mockLayerBitmap, mockOtherLayerBitmap)),
            eq(mockSerializerCallback),
            any()
        )
    }

    @Test
    fun `M reserve only the first bitmaps W resolveResourceIdFromDrawable() { detached layers over the walk limit }`(
        @Mock mockLayers: LayerDrawable
    ) {
        // Given
        val stubBitmaps = List(ResourceResolver.MAX_WALKED_DRAWABLES + 1) { mock<Bitmap>() }
        whenever(mockLayers.numberOfLayers).thenReturn(stubBitmaps.size)
        stubBitmaps.forEachIndexed { index, bitmap ->
            val stubLayerDrawable = stubBitmapDrawable(bitmap)
            whenever(mockLayers.getDrawable(index)).thenReturn(stubLayerDrawable)
        }
        testedResourceResolver = createResourceResolver(pendingImageRequests = mockPendingImageRequests)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockLayers)

        // Then
        verify(mockPendingImageRequests).start(
            eq(drawableRequestKey(drawable = mockLayers)),
            eq(0L),
            eq(stubBitmaps.take(ResourceResolver.MAX_WALKED_DRAWABLES - 1).toSet()),
            eq(mockSerializerCallback),
            any()
        )
    }

    @Test
    fun `M reserve the selected bitmap W resolveResourceIdFromDrawable() { detached container }`(
        @Mock mockContainer: StateListDrawable,
        @Mock mockSelectedBitmap: Bitmap
    ) {
        // Given
        val stubSelectedDrawable = stubBitmapDrawable(mockSelectedBitmap)
        whenever(mockContainer.current).thenReturn(stubSelectedDrawable)
        testedResourceResolver = createResourceResolver(pendingImageRequests = mockPendingImageRequests)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockContainer)

        // Then
        verify(mockPendingImageRequests).start(
            eq(drawableRequestKey(drawable = mockContainer)),
            eq(0L),
            eq(setOf(mockSelectedBitmap)),
            eq(mockSerializerCallback),
            any()
        )
    }

    @Test
    fun `M reserve nothing W resolveResourceIdFromDrawable() { detached wrapper wrapping itself }`(
        @Mock mockWrapper: ScaleDrawable
    ) {
        // Given
        whenever(mockWrapper.drawable).thenReturn(mockWrapper)
        testedResourceResolver = createResourceResolver(pendingImageRequests = mockPendingImageRequests)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockWrapper)

        // Then
        verify(mockPendingImageRequests).start(
            eq(drawableRequestKey(drawable = mockWrapper)),
            eq(0L),
            eq(emptySet()),
            eq(mockSerializerCallback),
            any()
        )
    }

    @Test
    fun `M fail the capture W resolveResourceIdFromDrawable() { detached bitmaps over the budget }`(
        @Mock mockOtherCallback: ResourceResolverCallback,
        @Mock mockOtherBitmap: Bitmap,
        @IntForgery(min = 1) fakeAllocationByteCount: Int
    ) {
        // Given
        val tasks = captureTasks()
        whenever(mockBitmap.allocationByteCount).thenReturn(PendingImageRequests.MAX_PENDING_BYTES.toInt())
        whenever(mockOtherBitmap.allocationByteCount).thenReturn(fakeAllocationByteCount)
        resolveDrawable(mockOtherCallback, drawable = mockBitmapDrawable)

        // When
        resolveDrawable(mockSerializerCallback, drawable = stubBitmapDrawable(mockOtherBitmap))

        // Then
        assertThat(tasks).hasSize(1)
        verify(mockSerializerCallback).onFailure()
    }

    @Test
    fun `M capture both W resolveResourceIdFromDrawable() { detached drawables sharing a bitmap over the budget }`(
        @Mock mockOtherCallback: ResourceResolverCallback
    ) {
        // Given
        val tasks = captureTasks()
        whenever(mockBitmap.allocationByteCount).thenReturn(PendingImageRequests.MAX_PENDING_BYTES.toInt())
        resolveDrawable(mockOtherCallback, drawable = mockBitmapDrawable)

        // When
        resolveDrawable(mockSerializerCallback, drawable = stubBitmapDrawable(mockBitmap))

        // Then
        assertThat(tasks).hasSize(2)
        verifyNoInteractions(mockSerializerCallback)
    }

    @Test
    fun `M capture again W resolveResourceIdFromDrawable() twice { drawable changes while the worker reads it }`(
        @Mock mockOtherCallback: ResourceResolverCallback
    ) {
        // Given
        val tasks = captureTasks()
        resolveDrawable(mockSerializerCallback)
        whenever(mockDrawableCopier.copy(mockDrawable, mockResources)).thenAnswer {
            resolveDrawable(mockOtherCallback)
            mockDrawable
        }

        // When
        tasks.single().run()

        // Then
        assertThat(tasks).hasSize(2)
    }

    @Test
    fun `M fail the capture W resolveResourceIdFromDrawable() { too many detached drawables held }`() {
        // Given
        val tasks = captureTasks()
        repeat(PendingImageRequests.MAX_HELD_DRAWABLES) {
            resolveDrawable(mock<ResourceResolverCallback>(), drawable = mock<Drawable>())
        }

        // When
        resolveDrawable(mockSerializerCallback, drawable = mock<Drawable>())

        // Then
        assertThat(tasks).hasSize(PendingImageRequests.MAX_HELD_DRAWABLES)
        verify(mockSerializerCallback).onFailure()
    }

    @Test
    fun `M fail the capture and propagate W resolveResourceIdFromDrawable() { drawing throws an error }`() {
        // Given
        val fakeError = StackOverflowError()
        whenever(
            mockDrawableUtils.createBitmapOfApproxSizeFromDrawable(
                drawable = any(),
                drawableWidth = any(),
                drawableHeight = any(),
                displayMetrics = any(),
                requestedSizeInBytes = anyOrNull(),
                config = anyOrNull(),
                bitmapCreationCallback = any()
            )
        ).thenThrow(fakeError)

        // When
        val actualError = assertThrows<StackOverflowError> { resolveDrawable(mockSerializerCallback) }

        // Then
        assertThat(actualError).isSameAs(fakeError)
        verify(mockSerializerCallback).onFailure()
    }

    @Test
    fun `M not schedule work W resolveResourceIdFromDrawable() { capture joined or refused }`() {
        // Given
        testedResourceResolver = createResourceResolver(pendingImageRequests = mockPendingImageRequests)

        // When
        resolveDrawable(mockSerializerCallback)

        // Then
        verify(
            mockPendingImageRequests
        ).start(eq(drawableRequestKey()), any(), any(), eq(mockSerializerCallback), any())
        verifyNoInteractions(mockExecutorService)
    }

    @Test
    fun `M resolve the image once for both captures W resolveResourceIdFromDrawable() { image in flight }`(
        @Mock mockOtherCallback: ResourceResolverCallback
    ) {
        // Given
        val tasks = captureTasks()

        // When
        resolveDrawable(mockSerializerCallback)
        resolveDrawable(mockOtherCallback)
        tasks.toList().forEach { it.run() }

        // Then
        assertThat(tasks).hasSize(1)
        verify(mockDrawableCopier).copy(mockDrawable, mockResources)
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
        verify(mockOtherCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M use the published resource and release the capture W resolveResourceIdFromDrawable() { resolved meanwhile }`(
        @Mock mockOtherCallback: ResourceResolverCallback
    ) {
        // Given
        whenever(mockBitmapCachesManager.getFromResourceCache(fakeResourceKey)).thenReturn(null, fakeResourceId, null)
        val tasks = captureTasks()

        // When
        resolveDrawable(mockSerializerCallback)
        resolveDrawable(mockOtherCallback)

        // Then
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
        assertThat(tasks).hasSize(1)
    }

    @Test
    fun `M capture each size W resolveResourceIdFromDrawable() twice { drawable in flight at another size }`(
        @Mock mockOtherCallback: ResourceResolverCallback,
        @IntForgery(min = 1, max = 1000) fakeWidth: Int,
        @IntForgery(min = 1, max = 1000) fakeHeight: Int
    ) {
        // Given
        val tasks = captureTasks()

        // When
        resolveDrawable(mockSerializerCallback, drawableWidth = fakeWidth, drawableHeight = fakeHeight)
        resolveDrawable(mockOtherCallback, drawableWidth = fakeWidth + 1, drawableHeight = fakeHeight)

        // Then
        assertThat(tasks).hasSize(2)
    }

    @Test
    fun `M capture with each copier W resolveResourceIdFromDrawable() twice { in flight, another copier }`(
        @Mock mockOtherCallback: ResourceResolverCallback
    ) {
        // Given
        val tasks = captureTasks()

        // When
        resolveDrawable(mockSerializerCallback)
        resolveDrawable(mockOtherCallback, drawableCopier = copierOf(mockDrawable))

        // Then
        assertThat(tasks).hasSize(2)
    }

    @Test
    fun `M capture with each copier W resolveResourceIdFromDrawable() twice { in flight, same copier class }`(
        @Mock mockOtherCallback: ResourceResolverCallback
    ) {
        // Given
        val tasks = captureTasks()

        // When
        resolveDrawable(mockSerializerCallback, drawableCopier = copierOf(mockDrawable))
        resolveDrawable(mockOtherCallback, drawableCopier = copierOf(mockDrawable))

        // Then
        assertThat(tasks).hasSize(2)
    }

    @Test
    fun `M resolve once W resolveResourceIdFromDrawable() twice { in flight, default copiers }`(
        @Mock mockOtherCallback: ResourceResolverCallback
    ) {
        // Given
        val tasks = captureTasks()

        // When
        resolveDrawable(mockSerializerCallback, drawableCopier = DefaultDrawableCopier())
        resolveDrawable(mockOtherCallback, drawableCopier = DefaultDrawableCopier())

        // Then
        assertThat(tasks).hasSize(1)
    }

    @Test
    fun `M capture the detached drawable W resolveResourceIdFromDrawable() twice { attached, then detached }`(
        @Mock mockView: View,
        @Mock mockOtherCallback: ResourceResolverCallback
    ) {
        // Given
        testedResourceResolver = createResourceResolver(drawableReferenceFactory = { WeakReference(null) })
        val tasks = captureTasks()
        whenever(mockDrawable.callback).thenReturn(mockView)
        resolveDrawable(mockSerializerCallback)
        whenever(mockDrawable.callback).thenReturn(null)

        // When
        resolveDrawable(mockOtherCallback)
        tasks.toList().forEach { it.run() }

        // Then
        assertThat(tasks).hasSize(2)
        verify(mockSerializerCallback).onFailure()
        verify(mockOtherCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M capture each drawable W resolveResourceIdFromDrawable() twice { custom key of two drawables }`(
        @StringForgery fakeCacheKey: String,
        @Mock mockOtherDrawable: Drawable,
        @Mock mockOtherCallback: ResourceResolverCallback
    ) {
        // Given
        whenever(mockDrawableCopier.copy(eq(mockOtherDrawable), any())).thenReturn(mockOtherDrawable)
        val tasks = captureTasks()

        // When
        resolveDrawable(mockSerializerCallback, customResourceIdCacheKey = fakeCacheKey)
        resolveDrawable(mockOtherCallback, drawable = mockOtherDrawable, customResourceIdCacheKey = fakeCacheKey)
        tasks.toList().forEach { it.run() }

        // Then
        assertThat(tasks).hasSize(2)
        verify(mockDrawableCopier).copy(mockDrawable, mockResources)
        verify(mockDrawableCopier).copy(mockOtherDrawable, mockResources)
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
        verify(mockOtherCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M resolve the image once W resolveResourceIdFromDrawable() twice { custom key of one drawable }`(
        @StringForgery fakeCacheKey: String,
        @Mock mockOtherCallback: ResourceResolverCallback
    ) {
        // Given
        val tasks = captureTasks()

        // When
        resolveDrawable(mockSerializerCallback, customResourceIdCacheKey = fakeCacheKey)
        resolveDrawable(mockOtherCallback, customResourceIdCacheKey = fakeCacheKey)
        tasks.toList().forEach { it.run() }

        // Then
        assertThat(tasks).hasSize(1)
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
        verify(mockOtherCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M only send resource once W resolveResourceIdFromDrawable() twice { same image }`() {
        // When
        resolveDrawable(mockSerializerCallback)
        resolveDrawable(mockSerializerCallback)

        // Then
        verify(mockRecordedDataQueueHandler).addResourceItem(
            identifier = eq(fakeResourceId),
            resourceData = eq(fakeImageCompressionByteArray),
            mimeType = anyOrNull()
        )
    }

    @Test
    fun `M return all callbacks W resolveResourceIdFromDrawable() { multiple threads }`(
        @Mock mockFirstCallback: ResourceResolverCallback,
        @Mock mockSecondCallback: ResourceResolverCallback,
        @Mock mockFirstDrawable: Drawable,
        @Mock mockSecondDrawable: Drawable,
        @StringForgery fakeFirstResourceId: String,
        @StringForgery fakeSecondResourceId: String,
        @StringForgery fakeFirstKey: String,
        @StringForgery fakeSecondKey: String
    ) {
        // Given
        whenever(mockBitmapCachesManager.generateResourceKeyFromDrawable(mockFirstDrawable)).thenReturn(fakeFirstKey)
        whenever(mockBitmapCachesManager.generateResourceKeyFromDrawable(mockSecondDrawable)).thenReturn(fakeSecondKey)
        whenever(mockBitmapCachesManager.getFromResourceCache(fakeFirstKey)).thenReturn(fakeFirstResourceId)
        whenever(mockBitmapCachesManager.getFromResourceCache(fakeSecondKey)).thenReturn(fakeSecondResourceId)

        val countDownLatch = CountDownLatch(2)
        val thread1 = Thread {
            resolveDrawable(
                mockFirstCallback,
                drawable = mockFirstDrawable,
                drawableWidth = fakeBitmapWidth,
                drawableHeight = fakeBitmapHeight
            )
            countDownLatch.countDown()
        }
        val thread2 = Thread {
            resolveDrawable(
                mockSecondCallback,
                drawable = mockSecondDrawable,
                drawableWidth = fakeBitmapWidth,
                drawableHeight = fakeBitmapHeight
            )
            countDownLatch.countDown()
        }

        // When
        thread1.start()
        thread2.start()

        // Then
        assertThat(countDownLatch.await(5, TimeUnit.SECONDS)).isTrue()
        verify(mockFirstCallback).onSuccess(fakeFirstResourceId)
        verify(mockSecondCallback).onSuccess(fakeSecondResourceId)
    }

    @Test
    fun `M fail the capture W resolveResourceIdFromDrawable() { task rejected }`() {
        // Given
        val fakeRejection = RejectedExecutionException()
        whenever(mockExecutorService.execute(any())).thenThrow(fakeRejection)

        // When
        resolveDrawable(mockSerializerCallback)

        // Then
        verify(mockSerializerCallback).onFailure()
        mockLogger.verifyLog(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            "Unable to schedule resolveResourceId task on the executor",
            throwable = fakeRejection
        )
    }

    @Test
    fun `M fail the capture and rethrow W resolveResourceIdFromDrawable() { executor throws }`() {
        // Given
        val fakeError = OutOfMemoryError()
        whenever(mockExecutorService.execute(any())).thenThrow(fakeError)

        // When / Then
        assertThatThrownBy { resolveDrawable(mockSerializerCallback) }.isSameAs(fakeError)
        verify(mockSerializerCallback).onFailure()
    }

    @Test
    fun `M return failure W resolveResourceIdFromDrawable() { createBitmapOfApproxSizeFromDrawable failed }`() {
        // Given
        whenever(
            mockDrawableUtils.createBitmapOfApproxSizeFromDrawable(
                drawable = any(),
                drawableWidth = any(),
                drawableHeight = any(),
                displayMetrics = any(),
                requestedSizeInBytes = anyOrNull(),
                config = anyOrNull(),
                bitmapCreationCallback = any()
            )
        ).then {
            (it.getArgument<ResourceResolver.BitmapCreationCallback>(6)).onFailure()
        }

        // When
        resolveDrawable(mockSerializerCallback)

        // Then
        verify(mockSerializerCallback).onFailure()
    }

    @Test
    fun `M not try to cache resourceId W resolveResourceIdFromDrawable() { hash fails }`() {
        // Given
        whenever(mockMD5HashGenerator.generate(any())).thenReturn(null)

        // When
        resolveDrawable(mockSerializerCallback)

        // Then
        verify(mockSerializerCallback).onFailure()
        verify(mockBitmapCachesManager, never()).putInResourceCache(any(), any())
    }

    @Test
    fun `M return the raster to the pool before failing W resolveResourceIdFromDrawable() { compression fails }`() {
        // Given
        whenever(mockWebPImageCompression.compressBitmap(mockBitmap)).thenReturn(ByteArray(0))

        // When
        resolveDrawable(mockSerializerCallback)

        // Then
        inOrder(mockBitmapCachesManager, mockSerializerCallback) {
            verify(mockBitmapCachesManager).putInBitmapPool(mockBitmap)
            verify(mockSerializerCallback).onFailure()
        }
    }

    @Test
    fun `M cache bitmap W resolveResourceIdFromDrawable() { not a BitmapDrawable }`(
        @Mock mockLayerDrawable: LayerDrawable
    ) {
        // Given
        whenever(mockDrawableCopier.copy(mockLayerDrawable, mockResources)).thenReturn(mockLayerDrawable)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockLayerDrawable)

        // Then
        verify(mockBitmapCachesManager).putInBitmapPool(mockBitmap)
    }

    @Test
    fun `M draw the drawable W resolveResourceIdFromDrawable() { bitmap drawable without a usable bitmap }`(
        forge: Forge
    ) {
        // Given
        when (forge.anInt(min = 0, max = 3)) {
            0 -> whenever(mockBitmapDrawable.bitmap).thenReturn(null)
            1 -> whenever(mockBitmap.width).thenReturn(0)
            else -> whenever(mockBitmap.height).thenReturn(0)
        }

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        verifyDrawn(mockBitmapDrawable)
        verifyNoInteractions(mockBitmapCopier)
    }

    @Test
    fun `M fail without drawing W resolveResourceIdFromDrawable() { bitmap that cannot be drawn into a raster }`(
        forge: Forge
    ) {
        // Given
        whenever(mockReservationEstimator.isDrawableBitmapTooLargeToCapture(mockBitmap)).thenReturn(true)
        when (forge.anInt(min = 0, max = 3)) {
            0 -> whenever(mockBitmap.isRecycled).thenReturn(true)
            1 -> whenever(mockReservationEstimator.isHardwareBitmap(mockBitmap)).thenReturn(true)
            else -> whenever(mockReservationEstimator.isUnpremultiplied(mockBitmap)).thenReturn(true)
        }

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        verify(mockSerializerCallback).onFailure()
        verifyNoInteractions(mockDrawableUtils)
    }

    @Test
    fun `M draw the drawable W resolveResourceIdFromDrawable() { tiled bitmap with unpremultiplied alpha }`(
        @BoolForgery fakeIsTiledHorizontally: Boolean,
        forge: Forge
    ) {
        // Given
        whenever(mockReservationEstimator.isDrawableBitmapTooLargeToCapture(mockBitmap)).thenReturn(true)
        whenever(mockReservationEstimator.isUnpremultiplied(mockBitmap)).thenReturn(true)
        val fakeTileMode = forge.getForgery<Shader.TileMode>()
        if (fakeIsTiledHorizontally) {
            whenever(mockBitmapDrawable.tileModeX).thenReturn(fakeTileMode)
        } else {
            whenever(mockBitmapDrawable.tileModeY).thenReturn(fakeTileMode)
        }

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        verifyDrawn(mockBitmapDrawable)
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M draw the copier's drawable W resolveResourceIdFromDrawable() { hardware bitmap replaced by the copier }`() {
        // Given
        whenever(mockReservationEstimator.isHardwareBitmap(mockBitmap)).thenReturn(true)
        whenever(mockDrawableCopier.copy(mockBitmapDrawable, mockResources)).thenReturn(mockDrawable)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        verifyDrawn(mockDrawable)
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M scale the bitmap and compress the result W resolveResourceIdFromDrawable() { bitmap drawable }`(
        @Mock mockScaledBitmap: Bitmap,
        @BoolForgery fakeIsHardware: Boolean,
        @BoolForgery fakeIsScaledDown: Boolean
    ) {
        // Given
        whenever(mockReservationEstimator.isHardwareBitmap(mockBitmap)).thenReturn(fakeIsHardware)
        whenever(mockReservationEstimator.isScaledDown(mockBitmap, fakeArgbByteCount)).thenReturn(fakeIsScaledDown)
        whenever(
            mockBitmapCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware = fakeIsHardware && fakeIsScaledDown)
        ).thenReturn(mockScaledBitmap)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        verify(mockWebPImageCompression).compressBitmap(mockScaledBitmap)
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M not cache bitmap W resolveResourceIdFromDrawable() { BitmapDrawable with bitmap not resized }`() {
        // Given
        whenever(mockBitmapCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware = false)).thenReturn(mockBitmap)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
        verify(mockBitmapCachesManager, never()).putInBitmapPool(any())
        verify(mockBitmap, never()).recycle()
    }

    @Test
    fun `M release a copy made by scaling W resolveResourceIdFromDrawable() { copy not pooled }`(
        @Mock mockScaledCopy: Bitmap
    ) {
        // Given
        whenever(mockScaledCopy.width).thenReturn(fakeBitmapWidth)
        whenever(mockScaledCopy.height).thenReturn(fakeBitmapHeight)
        whenever(mockBitmapCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware = false)).thenReturn(mockScaledCopy)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        inOrder(mockWebPImageCompression, mockScaledCopy, mockSerializerCallback) {
            verify(mockWebPImageCompression).compressBitmap(mockScaledCopy)
            verify(mockScaledCopy).recycle()
            verify(mockSerializerCallback).onSuccess(fakeResourceId)
        }
        verify(mockBitmapCachesManager, never()).putInBitmapPool(any())
        verify(mockBitmap, never()).recycle()
    }

    @Test
    fun `M cache bitmap W resolveResourceIdFromDrawable() { BitmapDrawable scaled down }`(
        @Mock mockScaledBitmap: Bitmap,
        @BoolForgery fakeIsWidthScaledDown: Boolean
    ) {
        // Given
        if (fakeIsWidthScaledDown) {
            whenever(mockScaledBitmap.width).thenReturn(fakeBitmapWidth - 1)
            whenever(mockScaledBitmap.height).thenReturn(fakeBitmapHeight)
        } else {
            whenever(mockScaledBitmap.width).thenReturn(fakeBitmapWidth)
            whenever(mockScaledBitmap.height).thenReturn(fakeBitmapHeight - 1)
        }
        whenever(mockBitmapCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware = false))
            .thenReturn(mockScaledBitmap)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        inOrder(mockBitmapCachesManager, mockSerializerCallback) {
            verify(mockBitmapCachesManager).putInBitmapPool(mockScaledBitmap)
            verify(mockSerializerCallback).onSuccess(fakeResourceId)
        }
        verify(mockScaledBitmap, never()).recycle()
    }

    @Test
    fun `M release the copy instead of caching it W resolveResourceIdFromDrawable() { copy made for the capture }`(
        @Mock mockScaledBitmap: Bitmap,
        forge: Forge
    ) {
        // Given
        whenever(mockScaledBitmap.width).thenReturn(fakeBitmapWidth - 1)
        whenever(mockScaledBitmap.height).thenReturn(fakeBitmapHeight - 1)
        val isScaledHardware = when (forge.anInt(min = 0, max = 3)) {
            0 -> {
                whenever(mockReservationEstimator.isHardwareBitmap(mockBitmap)).thenReturn(true)
                whenever(mockReservationEstimator.isScaledDown(mockBitmap, fakeArgbByteCount)).thenReturn(true)
                true
            }

            1 -> {
                whenever(mockReservationEstimator.isUnpremultiplied(mockBitmap)).thenReturn(true)
                false
            }

            else -> {
                whenever(mockBitmapCopier.isRgbaF16Bitmap(mockBitmap)).thenReturn(true)
                false
            }
        }
        whenever(mockBitmapCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware)).thenReturn(mockScaledBitmap)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        inOrder(mockWebPImageCompression, mockScaledBitmap, mockSerializerCallback) {
            verify(mockWebPImageCompression).compressBitmap(mockScaledBitmap)
            verify(mockScaledBitmap).recycle()
            verify(mockSerializerCallback).onSuccess(fakeResourceId)
        }
        verify(mockBitmapCachesManager, never()).putInBitmapPool(any())
    }

    @Test
    fun `M release the copy and fail W resolveResourceIdFromDrawable() { hash fails }`(
        @Mock mockScaledCopy: Bitmap
    ) {
        // Given
        whenever(mockScaledCopy.width).thenReturn(fakeBitmapWidth)
        whenever(mockScaledCopy.height).thenReturn(fakeBitmapHeight)
        whenever(mockBitmapCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware = false)).thenReturn(mockScaledCopy)
        whenever(mockMD5HashGenerator.generate(any())).thenReturn(null)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        inOrder(mockScaledCopy, mockSerializerCallback) {
            verify(mockScaledCopy).recycle()
            verify(mockSerializerCallback).onFailure()
        }
        verifyNoInteractions(mockDrawableUtils)
    }

    @Test
    fun `M release the copy and draw the drawable instead W resolveResourceIdFromDrawable() { compression fails }`(
        @Mock mockScaledCopy: Bitmap
    ) {
        // Given
        whenever(mockBitmapCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware = false)).thenReturn(mockScaledCopy)
        whenever(mockWebPImageCompression.compressBitmap(mockScaledCopy)).thenReturn(ByteArray(0))

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        inOrder(mockWebPImageCompression, mockScaledCopy, mockDrawableUtils, mockSerializerCallback) {
            verify(mockWebPImageCompression).compressBitmap(mockScaledCopy)
            verify(mockScaledCopy).recycle()
            verify(mockDrawableUtils).createBitmapOfApproxSizeFromDrawable(
                drawable = eq(mockBitmapDrawable),
                drawableWidth = any(),
                drawableHeight = any(),
                displayMetrics = any(),
                requestedSizeInBytes = anyOrNull(),
                config = anyOrNull(),
                bitmapCreationCallback = any()
            )
            verify(mockSerializerCallback).onSuccess(fakeResourceId)
        }
    }

    @Test
    fun `M keep the bitmap and draw the drawable W resolveResourceIdFromDrawable() { compression fails, no copy }`() {
        // Given
        whenever(mockBitmapCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware = false)).thenReturn(mockBitmap)
        whenever(mockWebPImageCompression.compressBitmap(mockBitmap))
            .thenReturn(ByteArray(0))
            .thenReturn(fakeImageCompressionByteArray)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        verify(mockBitmap, never()).recycle()
        verifyDrawn(mockBitmapDrawable)
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M draw the drawable instead W resolveResourceIdFromDrawable() { scaling its bitmap fails }`() {
        // Given
        whenever(mockBitmapCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware = false)).thenReturn(null)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        verifyDrawn(mockBitmapDrawable)
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M capture the copier's bitmap W resolveResourceIdFromDrawable() { copier returns another bitmap }`(
        @Mock mockCopiedDrawable: BitmapDrawable,
        @Mock mockOtherBitmap: Bitmap,
        @Mock mockScaledBitmap: Bitmap
    ) {
        // Given
        useCopiedBitmapDrawable(mockCopiedDrawable, mockOtherBitmap)
        whenever(mockBitmapCopier.scaleDrawableBitmap(mockOtherBitmap, isScaledHardware = false))
            .thenReturn(mockScaledBitmap)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        verify(mockWebPImageCompression).compressBitmap(mockScaledBitmap)
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M draw the copied drawable W resolveResourceIdFromDrawable() { copier's bitmap too large to capture }`(
        @Mock mockCopiedDrawable: BitmapDrawable,
        @Mock mockOtherBitmap: Bitmap
    ) {
        // Given
        useCopiedBitmapDrawable(mockCopiedDrawable, mockOtherBitmap)
        whenever(mockReservationEstimator.isDrawableBitmapTooLargeToCapture(mockOtherBitmap)).thenReturn(true)

        // When
        resolveDrawable(mockSerializerCallback, drawable = mockBitmapDrawable)

        // Then
        verifyDrawn(mockCopiedDrawable)
        verifyNoInteractions(mockBitmapCopier)
    }

    // endregion

    // region bitmap capture

    @Test
    fun `M fail without capturing W resolveResourceIdFromBitmap() { bitmap recycled }`() {
        // Given
        whenever(mockBitmap.isRecycled).thenReturn(true)

        // When
        resolveBitmap(mockSerializerCallback)

        // Then
        verify(mockSerializerCallback).onFailure()
        verifyNoInteractions(mockBitmapCopier)
    }

    @Test
    fun `M fail without capturing W resolveResourceIdFromBitmap() { bitmap too large to capture }`() {
        // Given
        whenever(mockReservationEstimator.isTooLargeToCapture(mockBitmap)).thenReturn(true)
        testedResourceResolver = createResourceResolver(pendingImageRequests = mockPendingImageRequests)

        // When
        resolveBitmap(mockSerializerCallback)

        // Then
        verify(mockSerializerCallback).onFailure()
        verifyNoInteractions(mockPendingImageRequests, mockBitmapCopier, mockExecutorService)
    }

    @Test
    fun `M reserve the estimated bytes W resolveResourceIdFromBitmap()`(
        @LongForgery(min = 1) fakeReservedBytes: Long,
        forge: Forge
    ) {
        // Given
        val fakeConfig = forge.aValueFrom(Bitmap.Config::class.java)
        useBitmapConfig(fakeConfig)
        whenever(
            mockReservationEstimator.estimateBitmapBytes(
                mockBitmap,
                fakeArgbByteCount,
                isAlpha8 = fakeConfig == Bitmap.Config.ALPHA_8,
                isHardware = fakeConfig == Bitmap.Config.HARDWARE
            )
        ).thenReturn(fakeReservedBytes)
        testedResourceResolver = createResourceResolver(pendingImageRequests = mockPendingImageRequests)

        // When
        resolveBitmap(mockSerializerCallback)

        // Then
        verify(mockPendingImageRequests)
            .start(any(), eq(fakeReservedBytes), eq(emptySet()), eq(mockSerializerCallback), any())
    }

    @Test
    fun `M capture on the calling thread and prepare in the task W resolveResourceIdFromBitmap()`(forge: Forge) {
        // Given
        val fakeConfig = forge.aValueFrom(Bitmap.Config::class.java)
        useBitmapConfig(fakeConfig)
        val tasks = captureTasks()

        // When
        resolveBitmap(mockSerializerCallback)
        val preparedBeforeTheTaskRan = mockingDetails(mockCapturedBitmap).invocations.isNotEmpty()
        tasks.single().run()

        // Then
        assertThat(preparedBeforeTheTaskRan).isFalse()
        inOrder(mockBitmapCopier, mockExecutorService, mockCapturedBitmap) {
            verify(mockBitmapCopier).captureBitmap(
                mockBitmap,
                fakeArgbByteCount,
                isAlpha8 = fakeConfig == Bitmap.Config.ALPHA_8,
                isHardware = fakeConfig == Bitmap.Config.HARDWARE
            )
            verify(mockExecutorService).execute(any())
            verify(mockCapturedBitmap).prepare()
        }
    }

    @Test
    fun `M compress the prepared bitmap and release it before completing W resolveResourceIdFromBitmap()`() {
        // When
        resolveBitmap(mockSerializerCallback)

        // Then
        inOrder(mockWebPImageCompression, mockCopiedBitmap, mockBitmapCachesManager, mockSerializerCallback) {
            verify(mockWebPImageCompression).compressBitmap(mockCopiedBitmap)
            verify(mockCopiedBitmap).recycle()
            verify(mockBitmapCachesManager).putInResourceCache(any(), eq(fakeResourceId))
            verify(mockSerializerCallback).onSuccess(fakeResourceId)
        }
        verify(mockCapturedBitmap, never()).release()
        verify(mockBitmap, never()).recycle()
    }

    @Test
    fun `M release the prepared bitmap before failing W resolveResourceIdFromBitmap() { compression fails }`() {
        // Given
        whenever(mockWebPImageCompression.compressBitmap(mockCopiedBitmap)).thenReturn(ByteArray(0))

        // When
        resolveBitmap(mockSerializerCallback)

        // Then
        inOrder(mockCopiedBitmap, mockSerializerCallback) {
            verify(mockCopiedBitmap).recycle()
            verify(mockSerializerCallback).onFailure()
        }
    }

    @Test
    fun `M release the prepared bitmap and fail W resolveResourceIdFromBitmap() { compression throws }`() {
        // Given
        val fakeError = IllegalStateException()
        whenever(mockWebPImageCompression.compressBitmap(mockCopiedBitmap)).thenThrow(fakeError)

        // When
        val actualError = assertThrows<IllegalStateException> { resolveBitmap(mockSerializerCallback) }

        // Then
        assertThat(actualError).isSameAs(fakeError)
        inOrder(mockCopiedBitmap, mockSerializerCallback) {
            verify(mockCopiedBitmap).recycle()
            verify(mockSerializerCallback).onFailure()
        }
    }

    @Test
    fun `M fail without scheduling work W resolveResourceIdFromBitmap() { capture fails }`() {
        // Given
        whenever(mockBitmapCopier.captureBitmap(any(), any(), any(), any())).thenReturn(null)

        // When
        resolveBitmap(mockSerializerCallback)

        // Then
        verify(mockSerializerCallback).onFailure()
        verifyNoInteractions(mockExecutorService)
    }

    @Test
    fun `M fail the capture and propagate W resolveResourceIdFromBitmap() { capture throws an error }`() {
        // Given
        val fakeError = OutOfMemoryError()
        whenever(mockBitmapCopier.captureBitmap(any(), any(), any(), any())).thenThrow(fakeError)

        // When
        val actualError = assertThrows<OutOfMemoryError> { resolveBitmap(mockSerializerCallback) }

        // Then
        assertThat(actualError).isSameAs(fakeError)
        verify(mockSerializerCallback).onFailure()
        verifyNoInteractions(mockExecutorService)
    }

    @Test
    fun `M fail without compressing W resolveResourceIdFromBitmap() { preparing the capture fails }`() {
        // Given
        whenever(mockCapturedBitmap.prepare()).thenReturn(null)

        // When
        resolveBitmap(mockSerializerCallback)

        // Then
        verify(mockSerializerCallback).onFailure()
        verifyNoInteractions(mockWebPImageCompression)
    }

    @Test
    fun `M release the capture and fail W resolveResourceIdFromBitmap() { task rejected }`() {
        // Given
        val fakeRejection = RejectedExecutionException()
        whenever(mockExecutorService.execute(any())).thenThrow(fakeRejection)

        // When
        resolveBitmap(mockSerializerCallback)

        // Then
        inOrder(mockCapturedBitmap, mockSerializerCallback) {
            verify(mockCapturedBitmap).release()
            verify(mockSerializerCallback).onFailure()
        }
        verify(mockCapturedBitmap, never()).prepare()
        mockLogger.verifyLog(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            "Unable to schedule resolveResourceId task on the executor",
            throwable = fakeRejection
        )
    }

    @Test
    fun `M release the capture, fail and rethrow W resolveResourceIdFromBitmap() { executor throws }`() {
        // Given
        val fakeError = OutOfMemoryError()
        whenever(mockExecutorService.execute(any())).thenThrow(fakeError)

        // When / Then
        assertThatThrownBy { resolveBitmap(mockSerializerCallback) }.isSameAs(fakeError)
        inOrder(mockCapturedBitmap, mockSerializerCallback) {
            verify(mockCapturedBitmap).release()
            verify(mockSerializerCallback).onFailure()
        }
    }

    @Test
    fun `M not capture W resolveResourceIdFromBitmap() { capture joined or refused }`() {
        // Given
        testedResourceResolver = createResourceResolver(pendingImageRequests = mockPendingImageRequests)

        // When
        resolveBitmap(mockSerializerCallback)

        // Then
        verify(mockPendingImageRequests).start(any(), any(), any(), eq(mockSerializerCallback), any())
        verifyNoInteractions(mockBitmapCopier, mockExecutorService)
    }

    @Test
    fun `M capture the bitmap once for both captures W resolveResourceIdFromBitmap() { bitmap in flight }`(
        @Mock mockOtherCallback: ResourceResolverCallback
    ) {
        // Given
        val tasks = captureTasks()

        // When
        resolveBitmap(mockSerializerCallback)
        resolveBitmap(mockOtherCallback)
        tasks.toList().forEach { it.run() }

        // Then
        assertThat(tasks).hasSize(1)
        verify(mockBitmapCopier).captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = false, isHardware = false)
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
        verify(mockOtherCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M use the published resource and release the capture W resolveResourceIdFromBitmap() { resolved meanwhile }`(
        @Mock mockOtherCallback: ResourceResolverCallback
    ) {
        // Given
        whenever(mockBitmapCachesManager.getFromResourceCache(any())).thenReturn(null, fakeResourceId, null)
        val tasks = captureTasks()

        // When
        resolveBitmap(mockSerializerCallback)
        resolveBitmap(mockOtherCallback)

        // Then
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
        verify(mockBitmapCopier).captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = false, isHardware = false)
        assertThat(tasks).hasSize(1)
    }

    @Test
    fun `M capture and compress once W resolveResourceIdFromBitmap() twice { unchanged bitmap }`(
        @Mock mockOtherCallback: ResourceResolverCallback
    ) {
        // Given
        useFakeResourceCache()

        // When
        resolveBitmap(mockSerializerCallback)
        resolveBitmap(mockOtherCallback)

        // Then
        verify(mockBitmapCopier).captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = false, isHardware = false)
        verify(mockWebPImageCompression).compressBitmap(mockCopiedBitmap)
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
        verify(mockOtherCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M use equal content keys across rasters W resolveResourceIdFromBitmap`(
        @LongForgery fakeSignature: Long
    ) {
        // Given
        testedResourceResolver = createResourceResolver(
            pendingImageRequests = mockPendingImageRequests,
            resourceItemCreationHandler = mockResourceItemCreationHandler
        )
        val fakeConfig = mockBitmap.config
        val fakeAlpha = mockBitmap.hasAlpha()
        val fakePremultiplied = mockBitmap.isPremultiplied
        val mockOtherBitmap = mock<Bitmap> {
            on { width } doReturn fakeBitmapWidth
            on { height } doReturn fakeBitmapHeight
            on { config } doReturn fakeConfig
            on { hasAlpha() } doReturn fakeAlpha
            on { isPremultiplied } doReturn fakePremultiplied
        }
        whenever(mockBuildSdkVersionProvider.isAtLeastO).thenReturn(false)

        // When
        testedResourceResolver.resolveResourceIdFromBitmap(mockBitmap, mockSerializerCallback, fakeSignature)
        testedResourceResolver.resolveResourceIdFromBitmap(mockOtherBitmap, mockSerializerCallback, fakeSignature)

        // Then
        argumentCaptor<CaptureKey> {
            verify(mockPendingImageRequests, times(2)).start(capture(), any(), any(), eq(mockSerializerCallback), any())
            assertThat(firstValue).isEqualTo(secondValue)
        }
        verify(mockBitmap, never()).colorSpace
        verify(mockOtherBitmap, never()).colorSpace
        verifyNoInteractions(mockExecutorService)
    }

    @Test
    fun `M keep content keys apart from ordinary bitmap keys W resolveResourceIdFromBitmap`(
        @LongForgery fakeSignature: Long
    ) {
        // Given
        testedResourceResolver = createResourceResolver(
            pendingImageRequests = mockPendingImageRequests,
            resourceItemCreationHandler = mockResourceItemCreationHandler
        )

        // When
        testedResourceResolver.resolveResourceIdFromBitmap(mockBitmap, mockSerializerCallback)
        testedResourceResolver.resolveResourceIdFromBitmap(mockBitmap, mockSerializerCallback, fakeSignature)

        // Then
        argumentCaptor<CaptureKey> {
            verify(mockPendingImageRequests, times(2)).start(capture(), any(), any(), eq(mockSerializerCallback), any())
            assertThat(firstValue).isNotEqualTo(secondValue)
        }
    }

    @Test
    fun `M keep changed content apart W resolveResourceIdFromBitmap`(
        @LongForgery(min = 0L, max = Long.MAX_VALUE - 1) fakeSignature: Long
    ) {
        // Given
        testedResourceResolver = createResourceResolver(
            pendingImageRequests = mockPendingImageRequests,
            resourceItemCreationHandler = mockResourceItemCreationHandler
        )

        // When
        testedResourceResolver.resolveResourceIdFromBitmap(mockBitmap, mockSerializerCallback, fakeSignature)
        testedResourceResolver.resolveResourceIdFromBitmap(mockBitmap, mockSerializerCallback, fakeSignature + 1)

        // Then
        argumentCaptor<CaptureKey> {
            verify(mockPendingImageRequests, times(2)).start(capture(), any(), any(), eq(mockSerializerCallback), any())
            assertThat(firstValue).isNotEqualTo(secondValue)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["alpha", "premultiplication", "colorSpace"])
    fun `M keep encoding settings apart W resolveResourceIdFromBitmap { full content signature }`(
        fakeSetting: String,
        @LongForgery fakeSignature: Long,
        @Mock mockColorSpace: ColorSpace,
        @Mock mockOtherColorSpace: ColorSpace
    ) {
        // Given
        testedResourceResolver = createResourceResolver(
            pendingImageRequests = mockPendingImageRequests,
            resourceItemCreationHandler = mockResourceItemCreationHandler
        )
        whenever(mockBuildSdkVersionProvider.isAtLeastO).thenReturn(true)
        when (fakeSetting) {
            "alpha" -> whenever(mockBitmap.hasAlpha()).thenReturn(false, true)
            "premultiplication" -> whenever(mockBitmap.isPremultiplied).thenReturn(false, true)
            else -> whenever(mockBitmap.colorSpace).thenReturn(mockColorSpace, mockOtherColorSpace)
        }

        // When
        testedResourceResolver.resolveResourceIdFromBitmap(mockBitmap, mockSerializerCallback, fakeSignature)
        testedResourceResolver.resolveResourceIdFromBitmap(mockBitmap, mockSerializerCallback, fakeSignature)

        // Then
        argumentCaptor<CaptureKey> {
            verify(mockPendingImageRequests, times(2)).start(capture(), any(), any(), eq(mockSerializerCallback), any())
            assertThat(firstValue).isNotEqualTo(secondValue)
        }
    }

    @Test
    fun `M capture again W resolveResourceIdFromBitmap() twice { bitmap changed in between }`(
        @IntForgery(min = 0, max = 1_000_000) fakeGenerationId: Int
    ) {
        // Given
        useFakeResourceCache()
        whenever(mockBitmap.generationId).thenReturn(fakeGenerationId, fakeGenerationId + 1)

        // When
        resolveBitmap(mockSerializerCallback)
        resolveBitmap(mockSerializerCallback)

        // Then
        verify(mockBitmapCopier, times(2))
            .captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = false, isHardware = false)
    }

    @Test
    fun `M capture again W resolveResourceIdFromBitmap() twice { alpha flag or color space changed in between }`(
        @Mock mockColorSpace: ColorSpace,
        @Mock mockOtherColorSpace: ColorSpace,
        forge: Forge
    ) {
        // Given
        useFakeResourceCache()
        when (forge.anInt(min = 0, max = 3)) {
            0 -> whenever(mockBitmap.hasAlpha()).thenReturn(true, false)
            1 -> whenever(mockBitmap.isPremultiplied).thenReturn(true, false)
            else -> {
                whenever(mockBuildSdkVersionProvider.isAtLeastO).thenReturn(true)
                whenever(mockBitmap.colorSpace).thenReturn(mockColorSpace, mockOtherColorSpace)
            }
        }

        // When
        resolveBitmap(mockSerializerCallback)
        resolveBitmap(mockSerializerCallback)

        // Then
        verify(mockBitmapCopier, times(2))
            .captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = false, isHardware = false)
    }

    @Test
    fun `M fail without throwing W resolveResourceIdFromBitmap() { recycled while its key is made }`() {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastO).thenReturn(true)
        whenever(mockBitmap.colorSpace).thenThrow(IllegalStateException())
        whenever(mockBitmapCopier.captureBitmap(any(), any(), any(), any())).thenReturn(null)

        // When
        assertDoesNotThrow { resolveBitmap(mockSerializerCallback) }

        // Then
        verify(mockSerializerCallback).onFailure()
    }

    @Test
    fun `M return all callbacks W resolveResourceIdFromBitmap() { multiple threads }`(
        @Mock mockFirstCallback: ResourceResolverCallback,
        @Mock mockSecondCallback: ResourceResolverCallback,
        @Mock mockFirstBitmap: Bitmap,
        @Mock mockSecondBitmap: Bitmap,
        @Mock mockFirstCapturedBitmap: CapturedBitmap,
        @Mock mockSecondCapturedBitmap: CapturedBitmap,
        @Mock mockFirstCopy: Bitmap,
        @Mock mockSecondCopy: Bitmap,
        @StringForgery fakeFirstResourceId: String,
        @StringForgery fakeSecondResourceId: String,
        forge: Forge
    ) {
        // Given
        val firstBitmapCompression = forge.aString().toByteArray()
        val secondBitmapCompression = forge.aString().toByteArray()
        whenever(mockBitmapCopier.captureBitmap(eq(mockFirstBitmap), any(), any(), any()))
            .thenReturn(mockFirstCapturedBitmap)
        whenever(mockBitmapCopier.captureBitmap(eq(mockSecondBitmap), any(), any(), any()))
            .thenReturn(mockSecondCapturedBitmap)
        whenever(mockFirstCapturedBitmap.prepare()).thenReturn(mockFirstCopy)
        whenever(mockSecondCapturedBitmap.prepare()).thenReturn(mockSecondCopy)
        whenever(mockWebPImageCompression.compressBitmap(mockFirstCopy)).thenReturn(firstBitmapCompression)
        whenever(mockWebPImageCompression.compressBitmap(mockSecondCopy)).thenReturn(secondBitmapCompression)
        whenever(mockMD5HashGenerator.generate(firstBitmapCompression)).thenReturn(fakeFirstResourceId)
        whenever(mockMD5HashGenerator.generate(secondBitmapCompression)).thenReturn(fakeSecondResourceId)
        val countDownLatch = CountDownLatch(2)
        val thread1 = Thread {
            testedResourceResolver.resolveResourceIdFromBitmap(
                bitmap = mockFirstBitmap,
                resourceResolverCallback = mockFirstCallback
            )
            countDownLatch.countDown()
        }
        val thread2 = Thread {
            testedResourceResolver.resolveResourceIdFromBitmap(
                bitmap = mockSecondBitmap,
                resourceResolverCallback = mockSecondCallback
            )
            countDownLatch.countDown()
        }

        // When
        thread1.start()
        thread2.start()

        // Then
        assertThat(countDownLatch.await(5, TimeUnit.SECONDS)).isTrue()
        verify(mockFirstCallback).onSuccess(fakeFirstResourceId)
        verify(mockSecondCallback).onSuccess(fakeSecondResourceId)
    }

    // endregion

    // region path capture

    @Test
    fun `M draw a copy of the path W resolveResourceIdFromPath()`() {
        // When
        resolvePath(mockSerializerCallback)

        // Then
        argumentCaptor<Path> {
            verify(mockPathUtils).convertPathToBitmap(capture(), any(), any(), any(), any())
            assertThat(firstValue).isNotSameAs(mockPath)
        }
    }

    @Test
    fun `M cache the resource under the hash of its pixels W resolveResourceIdFromPath()`(
        @StringForgery fakePixelsHash: String
    ) {
        // Given
        whenever(mockMD5HashGenerator.generate(fakePathPixels)).thenReturn(fakePixelsHash)

        // When
        resolvePath(mockSerializerCallback)

        // Then
        verify(mockBitmapCachesManager).putInResourceCache(
            "path-$fakePixelsHash-${fakePathWidth}x$fakePathHeight",
            fakeResourceId
        )

        verify(mockSerializerCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M return the cached resource W resolveResourceIdFromPath() twice`() {
        // Given
        useFakeResourceCache()

        // When
        resolvePath(mockSerializerCallback)
        resolvePath(mockSerializerCallback)

        // Then
        verify(mockWebPImageCompression).compressBitmap(mockPathBitmap)
        verify(mockBitmapCachesManager, times(2)).putInBitmapPool(mockPathBitmap)
        verify(mockSerializerCallback, times(2)).onSuccess(fakeResourceId)
    }

    @Test
    fun `M not reuse the cached resource W resolveResourceIdFromPath() { different pixels }`(
        @Mock mockOtherPathBitmap: Bitmap,
        @StringForgery fakePixelsHash: String,
        @StringForgery fakeOtherPixelsHash: String
    ) {
        // Given
        assumeTrue(fakePixelsHash != fakeOtherPixelsHash)
        useFakeResourceCache()
        val fakeOtherPathPixels = fakePathPixels + 0x1
        stubPathBitmap(mockOtherPathBitmap, fakeOtherPathPixels)
        whenever(mockPathUtils.convertPathToBitmap(any(), any(), any(), any(), any()))
            .thenReturn(mockPathBitmap, mockOtherPathBitmap)
        whenever(mockMD5HashGenerator.generate(fakePathPixels)).thenReturn(fakePixelsHash)
        whenever(mockMD5HashGenerator.generate(fakeOtherPathPixels)).thenReturn(fakeOtherPixelsHash)

        // When
        resolvePath(mockSerializerCallback)
        resolvePath(mockSerializerCallback)

        // Then
        verify(mockWebPImageCompression).compressBitmap(mockPathBitmap)
        verify(mockWebPImageCompression).compressBitmap(mockOtherPathBitmap)
    }

    @Test
    fun `M return the cached resource without drawing W resolveResourceIdFromPath() { cache hit, key provided }`(
        @StringForgery fakeCacheKey: String
    ) {
        // Given
        whenever(mockBitmapCachesManager.getFromResourceCache(fakeCacheKey)).thenReturn(fakeResourceId)

        // When
        resolvePath(mockSerializerCallback, customResourceIdCacheKey = fakeCacheKey)

        // Then
        verifyNoInteractions(mockPathUtils)
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M cache the resource under the custom key W resolveResourceIdFromPath() { cache miss, key provided }`(
        @StringForgery fakeCacheKey: String
    ) {
        // When
        resolvePath(mockSerializerCallback, customResourceIdCacheKey = fakeCacheKey)

        // Then
        verify(mockPathBitmap, never()).copyPixelsToBuffer(any())
        verify(mockBitmapCachesManager).putInResourceCache(fakeCacheKey, fakeResourceId)
    }

    @Test
    fun `M not cache the resource W resolveResourceIdFromPath() { pixels hash failed }`() {
        // Given
        whenever(mockMD5HashGenerator.generate(fakePathPixels)).thenReturn(null)

        // When
        resolvePath(mockSerializerCallback)

        // Then
        verify(mockBitmapCachesManager, never()).putInResourceCache(any(), any())
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M notify failure W resolveResourceIdFromPath() { path not drawn }`() {
        // Given
        whenever(mockPathUtils.convertPathToBitmap(any(), any(), any(), any(), any())).thenReturn(null)

        // When
        resolvePath(mockSerializerCallback)

        // Then
        verify(mockSerializerCallback).onFailure()
        verifyNoInteractions(mockWebPImageCompression)
    }

    // endregion

    @Test
    fun `M reencode cached resource W resolveResourceIdFromBitmap { resource window expired }`() {
        // Given
        useExpiredResourceWindow()
        whenever(mockBitmapCachesManager.getFromResourceCache(any())).thenReturn(fakeResourceId)

        // When
        resolveBitmap(mockSerializerCallback)

        // Then
        verify(mockBitmapCopier).captureBitmap(eq(mockBitmap), eq(fakeArgbByteCount), eq(false), any())
        verify(mockResourceItemCreationHandler).queueItem(eq(fakeResourceId), eq(fakeImageCompressionByteArray), any())
        verify(mockImageRequest).onSuccess(fakeResourceId)
        verifyNoInteractions(mockSerializerCallback)
    }

    @Test
    fun `M reencode cached resource W resolveResourceIdFromDrawable { resource window expired }`() {
        // Given
        useExpiredResourceWindow()
        whenever(mockBitmapCachesManager.getFromResourceCache(fakeResourceKey)).thenReturn(fakeResourceId)

        // When
        testedResourceResolver.resolveResourceIdFromDrawable(
            mockResources,
            mockDisplayMetrics,
            mockDrawable,
            mockDrawableCopier,
            fakeBitmapWidth,
            fakeBitmapHeight,
            null,
            mockSerializerCallback
        )

        // Then
        verify(mockResourceItemCreationHandler).queueItem(eq(fakeResourceId), eq(fakeImageCompressionByteArray), any())
        verify(mockImageRequest).onSuccess(fakeResourceId)
        verifyNoInteractions(mockSerializerCallback)
    }

    @Test
    fun `M reencode cached resource W resolveResourceIdFromPath { resource window expired }`(@Mock mockPath: Path) {
        // Given
        useExpiredResourceWindow()
        whenever(mockBitmapCachesManager.getFromResourceCache(fakeResourceKey)).thenReturn(fakeResourceId)
        whenever(mockPathUtils.convertPathToBitmap(any(), any(), any(), any(), any())).thenReturn(mockBitmap)

        // When
        testedResourceResolver.resolveResourceIdFromPath(
            path = mockPath,
            strokeColor = 0,
            strokeWidth = 1,
            desiredWidth = fakeBitmapWidth,
            desiredHeight = fakeBitmapHeight,
            customResourceIdCacheKey = fakeResourceKey,
            resourceResolverCallback = mockSerializerCallback
        )

        // Then
        verify(mockResourceItemCreationHandler).queueItem(eq(fakeResourceId), eq(fakeImageCompressionByteArray), any())
        verify(mockImageRequest).onSuccess(fakeResourceId)
    }

    @Test
    fun `M reencode cached resource W resolveResourceIdFromBitmap { alpha8 resource window expired }`(
        @Mock mockAlpha8Copy: Bitmap,
        @Mock mockCacheKey: Alpha8CacheKey
    ) {
        // Given
        useExpiredResourceWindow()
        whenever(mockBitmap.config).thenReturn(Bitmap.Config.ALPHA_8)
        usePreparedAlpha8Bitmap(mockAlpha8Copy)
        whenever(mockAlpha8ResourceCache.generateKey(mockAlpha8Copy)).thenReturn(mockCacheKey)
        whenever(mockAlpha8ResourceCache.get(mockCacheKey)).thenReturn(fakeResourceId)
        whenever(mockAlpha8BitmapConverter.convertAlpha8BitmapToArgb8888(mockAlpha8Copy)).thenReturn(mockCopiedBitmap)

        // When
        resolveBitmap(mockSerializerCallback)

        // Then
        verify(mockAlpha8BitmapConverter).convertAlpha8BitmapToArgb8888(mockAlpha8Copy)
        verify(mockResourceItemCreationHandler).queueItem(eq(fakeResourceId), eq(fakeImageCompressionByteArray), any())
        verify(mockImageRequest).onSuccess(fakeResourceId)
    }

    // region Alpha8 bitmap tests

    @Test
    fun `M return cached resourceId W resolveResourceIdFromBitmap() { ALPHA_8 bitmap, cache hit }`(
        @Mock mockAlpha8Copy: Bitmap,
        @Mock mockCacheKey: Alpha8CacheKey
    ) {
        // Given
        usePreparedAlpha8Bitmap(mockAlpha8Copy)
        whenever(mockAlpha8ResourceCache.generateKey(mockAlpha8Copy)).thenReturn(mockCacheKey)
        whenever(mockAlpha8ResourceCache.get(mockCacheKey)).thenReturn(fakeResourceId)

        // When
        resolveBitmap(mockSerializerCallback)

        // Then
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
        verifyNoInteractions(mockAlpha8BitmapConverter, mockWebPImageCompression)
    }

    @Test
    fun `M convert, cache and release W resolveResourceIdFromBitmap() { ALPHA_8 bitmap, cache miss }`(
        @Mock mockAlpha8Copy: Bitmap,
        @Mock mockConvertedBitmap: Bitmap,
        @Mock mockCacheKey: Alpha8CacheKey
    ) {
        // Given
        usePreparedAlpha8Bitmap(mockAlpha8Copy)
        whenever(mockAlpha8ResourceCache.generateKey(mockAlpha8Copy)).thenReturn(mockCacheKey)
        whenever(mockAlpha8ResourceCache.get(mockCacheKey)).thenReturn(null)
        whenever(mockAlpha8BitmapConverter.convertAlpha8BitmapToArgb8888(mockAlpha8Copy))
            .thenReturn(mockConvertedBitmap)

        // When
        resolveBitmap(mockSerializerCallback)

        // Then
        inOrder(
            mockAlpha8BitmapConverter,
            mockWebPImageCompression,
            mockConvertedBitmap,
            mockAlpha8ResourceCache,
            mockAlpha8Copy,
            mockSerializerCallback
        ) {
            verify(mockAlpha8BitmapConverter).convertAlpha8BitmapToArgb8888(mockAlpha8Copy)
            verify(mockWebPImageCompression).compressBitmap(mockConvertedBitmap)
            verify(mockConvertedBitmap).recycle()
            verify(mockAlpha8ResourceCache).put(mockCacheKey, fakeResourceId)
            verify(mockAlpha8Copy).recycle()
            verify(mockSerializerCallback).onSuccess(fakeResourceId)
        }
    }

    @Test
    fun `M fail W resolveResourceIdFromBitmap() { ALPHA_8 conversion fails }`(
        @Mock mockAlpha8Copy: Bitmap
    ) {
        // Given
        usePreparedAlpha8Bitmap(mockAlpha8Copy)
        whenever(mockAlpha8BitmapConverter.convertAlpha8BitmapToArgb8888(mockAlpha8Copy)).thenReturn(null)

        // When
        resolveBitmap(mockSerializerCallback)

        // Then
        verify(mockSerializerCallback).onFailure()
        verifyNoInteractions(mockWebPImageCompression)
    }

    @Test
    fun `M not use alpha8 cache W resolveResourceIdFromBitmap() { non-alpha8 bitmap }`() {
        // Given
        whenever(mockCopiedBitmap.config).thenReturn(Bitmap.Config.ARGB_8888)

        // When
        resolveBitmap(mockSerializerCallback)

        // Then
        verifyNoInteractions(mockAlpha8ResourceCache, mockAlpha8BitmapConverter)
        verify(mockSerializerCallback).onSuccess(fakeResourceId)
    }

    // endregion

    private fun createResourceResolver(
        pendingImageRequests: PendingImageRequests = PendingImageRequests(mockLogger, maxHeapBytes = Long.MAX_VALUE),
        drawableReferenceFactory: (Drawable) -> WeakReference<Drawable> = { WeakReference(it) },
        resourceItemCreationHandler: ResourceItemCreationHandler =
            ResourceItemCreationHandler(mockRecordedDataQueueHandler),
        resourceIdIsCurrent: (String) -> Boolean = { true }
    ): ResourceResolver = ResourceResolver(
        applicationContext = mockApplicationContext,
        logger = mockLogger,
        pathUtils = mockPathUtils,
        threadPoolExecutor = mockImageWorkExecutor,
        drawableUtils = mockDrawableUtils,
        webPImageCompression = mockWebPImageCompression,
        md5HashGenerator = mockMD5HashGenerator,
        recordedDataQueueHandler = mockRecordedDataQueueHandler,
        bitmapCachesManager = mockBitmapCachesManager,
        alpha8BitmapConverter = mockAlpha8BitmapConverter,
        alpha8ResourceCache = mockAlpha8ResourceCache,
        pendingImageRequests = pendingImageRequests,
        drawableReferenceFactory = drawableReferenceFactory,
        buildSdkVersionProvider = mockBuildSdkVersionProvider,
        reservationEstimator = mockReservationEstimator,
        bitmapCopier = mockBitmapCopier,
        resourceItemCreationHandler = resourceItemCreationHandler,
        resourceIdIsCurrent = resourceIdIsCurrent
    )

    private fun resolveBitmap(callback: ResourceResolverCallback) {
        testedResourceResolver.resolveResourceIdFromBitmap(bitmap = mockBitmap, resourceResolverCallback = callback)
    }

    private fun resolveDrawable(
        callback: ResourceResolverCallback,
        drawable: Drawable = mockDrawable,
        drawableWidth: Int = 0,
        drawableHeight: Int = 0,
        customResourceIdCacheKey: String? = null,
        drawableCopier: DrawableCopier = mockDrawableCopier
    ) {
        testedResourceResolver.resolveResourceIdFromDrawable(
            resources = mockResources,
            displayMetrics = mockDisplayMetrics,
            originalDrawable = drawable,
            drawableCopier = drawableCopier,
            drawableWidth = drawableWidth,
            drawableHeight = drawableHeight,
            customResourceIdCacheKey = customResourceIdCacheKey,
            resourceResolverCallback = callback
        )
    }

    private fun resolvePath(
        callback: ResourceResolverCallback,
        strokeColor: Int = fakeStrokeColor,
        customResourceIdCacheKey: String? = null
    ) {
        testedResourceResolver.resolveResourceIdFromPath(
            path = mockPath,
            strokeColor = strokeColor,
            strokeWidth = fakeStrokeWidth,
            desiredWidth = fakePathWidth,
            desiredHeight = fakePathHeight,
            customResourceIdCacheKey = customResourceIdCacheKey,
            resourceResolverCallback = callback
        )
    }

    private fun stubPathBitmap(bitmap: Bitmap, pixels: ByteArray) {
        whenever(bitmap.width).thenReturn(fakePathWidth)
        whenever(bitmap.height).thenReturn(fakePathHeight)
        whenever(bitmap.byteCount).thenReturn(pixels.size)
        doAnswer { it.getArgument<ByteBuffer>(0).put(pixels) }.whenever(bitmap).copyPixelsToBuffer(any())
    }

    private fun useFakeResourceCache() {
        val fakeResourceCache = mutableMapOf<String, String>()
        doAnswer {
            fakeResourceCache[it.getArgument(0)] = it.getArgument(1)
        }.whenever(mockBitmapCachesManager).putInResourceCache(any(), any())
        whenever(mockBitmapCachesManager.getFromResourceCache(any())).thenAnswer {
            fakeResourceCache[it.getArgument<String>(0)]
        }
    }

    private fun captureTasks(): MutableList<Runnable> {
        val tasks = mutableListOf<Runnable>()
        whenever(mockExecutorService.execute(any())).then {
            tasks += it.getArgument<Runnable>(0)
            null
        }
        return tasks
    }

    private fun useBitmapConfig(config: Bitmap.Config) {
        whenever(mockBitmap.config).thenReturn(config)
        whenever(mockReservationEstimator.isHardwareBitmap(mockBitmap)).thenReturn(config == Bitmap.Config.HARDWARE)
    }

    private fun usePreparedAlpha8Bitmap(preparedBitmap: Bitmap) {
        whenever(mockBitmap.config).thenReturn(Bitmap.Config.ALPHA_8)
        whenever(preparedBitmap.config).thenReturn(Bitmap.Config.ALPHA_8)
        whenever(mockCapturedBitmap.prepare()).thenReturn(preparedBitmap)
    }

    private fun useCopiedBitmapDrawable(copiedDrawable: BitmapDrawable, bitmap: Bitmap) {
        whenever(bitmap.width).thenReturn(fakeBitmapWidth)
        whenever(bitmap.height).thenReturn(fakeBitmapHeight)
        whenever(copiedDrawable.bitmap).thenReturn(bitmap)
        whenever(mockDrawableCopier.copy(mockBitmapDrawable, mockResources)).thenReturn(copiedDrawable)
    }

    // Like the copier a mapper creates for each snapshot, each call makes another instance of the same class.
    private fun copierOf(copy: Drawable) = DrawableCopier { _, _ -> copy }

    private fun stubBitmapDrawable(bitmap: Bitmap): BitmapDrawable = mock { on { this.bitmap } doReturn bitmap }

    private fun drawableRequestKey(
        drawable: Drawable = mockDrawable,
        width: Int = 0,
        height: Int = 0,
        isAttached: Boolean = false
    ): CaptureKey = CaptureKey.OfDrawable(
        drawable = drawable,
        copier = mockDrawableCopier,
        resources = mockResources,
        displayMetrics = mockDisplayMetrics,
        width = width,
        height = height,
        customResourceIdCacheKey = null,
        holdsDrawableStrongly = !isAttached
    )

    private fun verifyDrawn(drawable: Drawable) {
        verify(mockDrawableUtils).createBitmapOfApproxSizeFromDrawable(
            drawable = eq(drawable),
            drawableWidth = any(),
            drawableHeight = any(),
            displayMetrics = any(),
            requestedSizeInBytes = anyOrNull(),
            config = anyOrNull(),
            bitmapCreationCallback = any()
        )
    }
    private fun useExpiredResourceWindow() {
        whenever(mockPendingImageRequests.start(any(), any(), any(), any(), any())).thenReturn(mockImageRequest)
        testedResourceResolver = createResourceResolver(
            pendingImageRequests = mockPendingImageRequests,
            resourceItemCreationHandler = mockResourceItemCreationHandler,
            resourceIdIsCurrent = { false }
        )
    }
}
