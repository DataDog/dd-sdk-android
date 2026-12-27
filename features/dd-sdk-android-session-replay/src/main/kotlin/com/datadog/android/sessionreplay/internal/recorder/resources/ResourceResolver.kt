/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableContainer
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.LayerDrawable
import android.util.DisplayMetrics
import android.view.View
import androidx.annotation.AnyThread
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.internal.async.DataQueueHandler
import com.datadog.android.sessionreplay.internal.utils.DrawableUtils
import com.datadog.android.sessionreplay.internal.utils.PathUtils
import com.datadog.android.sessionreplay.recorder.resources.DrawableCopier
import com.datadog.android.sessionreplay.recorder.wrappers.BitmapWrapper
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@Suppress("TooManyFunctions")
internal class ResourceResolver(
    private val applicationContext: Context,
    private val bitmapCachesManager: BitmapCachesManager,
    private val pathUtils: PathUtils,
    internal val threadPoolExecutor: ExecutorService = THREADPOOL_EXECUTOR,
    private val drawableUtils: DrawableUtils,
    private val webPImageCompression: ImageCompression,
    private val logger: InternalLogger,
    private val md5HashGenerator: MD5HashGenerator,
    recordedDataQueueHandler: DataQueueHandler,
    private val alpha8BitmapConverter: BitmapConverter = Alpha8BitmapConverter(logger),
    private val alpha8ResourceCache: Alpha8ResourceCache = DefaultAlpha8ResourceCache(
        signatureGenerator = DefaultBitmapSignatureGenerator()
    ),
    private val resourceItemCreationHandler: ResourceItemCreationHandler = ResourceItemCreationHandler(
        recordedDataQueueHandler = recordedDataQueueHandler
    ),
    private val pendingImageRequests: PendingImageRequests = PendingImageRequests(logger),
    private val drawableReferenceFactory: (Drawable) -> WeakReference<Drawable> = { WeakReference(it) },
    private val buildSdkVersionProvider: BuildSdkVersionProvider = BuildSdkVersionProvider.DEFAULT,
    private val reservationEstimator: ImageReservationEstimator =
        ImageReservationEstimator(buildSdkVersionProvider, pendingImageRequests.maxPendingBytes),
    private val bitmapCopier: BitmapCopier =
        BitmapCopier(logger, drawableUtils, BitmapWrapper(logger), reservationEstimator, buildSdkVersionProvider),
    private val resourceIdIsCurrent: (String) -> Boolean = { true }
) {
    private val imageWorkExecutor = threadPoolExecutor as? ImageWorkExecutor ?: ImageWorkExecutor(threadPoolExecutor)
    private val imageWorkOwner = imageWorkExecutor.owner()

    internal val imageWorkCompletionVersion: Long get() = imageWorkExecutor.completionVersion

    internal fun whenImageWorkCompletes(observedVersion: Long, callback: () -> Unit) {
        imageWorkOwner.awaitCompletion(observedVersion, callback)
    }

    internal fun resumeImageWork() { imageWorkOwner.open() }

    internal fun stopImageWork() { imageWorkOwner.close() }

    internal fun registerCallbacks() {
        imageWorkOwner.open()
        applicationContext.registerComponentCallbacks(alpha8ResourceCache)
        bitmapCachesManager.registerCallbacks(applicationContext)
    }

    internal fun unregisterCallbacks() {
        stopImageWork()
        applicationContext.unregisterComponentCallbacks(alpha8ResourceCache)
        bitmapCachesManager.unregisterCallbacks(applicationContext)
    }

    /** Whether this ID was registered in the current resource-hash retention window. */
    internal fun isResourceIdCurrent(resourceId: String): Boolean = resourceIdIsCurrent(resourceId)

    // region internal

    @AnyThread
    internal fun resolveResourceIdFromBitmap(
        bitmap: Bitmap,
        resourceResolverCallback: ResourceResolverCallback
    ) = resolveBitmap(bitmap, resourceResolverCallback, contentSignature = null)

    /** Shares SDK-owned, unmasked pixels by their full-content signature and encoding settings. */
    @AnyThread
    internal fun resolveResourceIdFromBitmap(
        bitmap: Bitmap,
        resourceResolverCallback: ResourceResolverCallback,
        contentSignature: Long
    ) = resolveBitmap(bitmap, resourceResolverCallback, contentSignature)

    @Suppress("ReturnCount")
    private fun resolveBitmap(
        bitmap: Bitmap,
        resourceResolverCallback: ResourceResolverCallback,
        contentSignature: Long?
    ) {
        if (bitmap.isRecycled) {
            resourceResolverCallback.onFailure()
            return
        }
        // An unchanged bitmap is recognized before any copy, so it costs no pixels or compression.
        val resourceKey = generateBitmapKey(bitmap, contentSignature)
        val resourceId = getCurrentResourceFromCache(resourceKey)
        if (resourceId != null) {
            resourceResolverCallback.onSuccess(resourceId)
            return
        }

        val isAlpha8 = bitmap.config == Bitmap.Config.ALPHA_8
        val isHardware = reservationEstimator.isHardwareBitmap(bitmap)
        // Every bitmap is processed as ARGB_8888, whether copied here or converted from ALPHA_8 on the worker.
        val argbByteCount = reservationEstimator.argbBytes(bitmap)
        if (reservationEstimator.isTooLargeToCapture(bitmap)) {
            resourceResolverCallback.onFailure()
            return
        }
        val request = pendingImageRequests.start(
            key = if (contentSignature == null) {
                CaptureKey.OfBitmap(resourceKey)
            } else {
                CaptureKey.OfBitmapContent(resourceKey)
            },
            reservedBytes = reservationEstimator.estimateBitmapBytes(
                bitmap,
                argbByteCount,
                isAlpha8 = isAlpha8,
                isHardware = isHardware
            ),
            bitmaps = emptySet(),
            callback = resourceResolverCallback,
            findPublishedResource = { getCurrentResourceFromCache(resourceKey) }
        ) ?: return
        val reservation = reserveImageWork(request) ?: return
        var captured: CapturedBitmap? = null
        try {
            captured = bitmapCopier.captureBitmap(bitmap, argbByteCount, isAlpha8 = isAlpha8, isHardware = isHardware)
        } finally {
            // A copy that fails or throws must not leave the captures waiting forever; a throwable still propagates.
            if (captured == null) {
                try { request.onFailure() } finally { reservation.release() }
            }
        }
        val capturedBitmap = captured ?: return

        executeImageTask(request, reservation, onCancelled = { capturedBitmap.release() }) {
            @Suppress("ThreadSafety") // This task runs on the resource executor.
            processCapturedBitmap(capturedBitmap, resourceKey, request)
        }
    }

    @MainThread
    internal fun resolveResourceIdFromPath(
        path: Path,
        strokeColor: Int,
        strokeWidth: Int,
        desiredWidth: Int,
        desiredHeight: Int,
        customResourceIdCacheKey: String?,
        resourceResolverCallback: ResourceResolverCallback
    ) {
        val request = pendingImageRequests.start(
            CaptureKey.OfPath(),
            0L,
            emptySet(),
            resourceResolverCallback
        ) {
            customResourceIdCacheKey?.let { getCurrentResourceFromCache(it) }
        } ?: return
        // The UI may mutate its path on the next draw; the worker must read a detached copy.
        val pathCopy = Path(path)
        executeImageTask(request) {
            if (customResourceIdCacheKey != null) {
                val resourceId = getCurrentResourceFromCache(customResourceIdCacheKey)
                if (resourceId != null) {
                    request.onSuccess(resourceId)
                    return@executeImageTask
                }
            }

            val bitmap = pathUtils.convertPathToBitmap(
                checkPath = pathCopy,
                checkmarkColor = strokeColor,
                desiredWidth = desiredWidth,
                desiredHeight = desiredHeight,
                strokeWidth = strokeWidth
            )

            if (bitmap == null) {
                request.onFailure()
                return@executeImageTask
            }

            // Without a custom key, the drawn image is the key: drawing is cheap next to encoding, and a resource is
            // reused only for the same pixels, whatever the path geometry, color, stroke or size.
            val key = customResourceIdCacheKey ?: generatePixelsKey(bitmap)
            if (customResourceIdCacheKey == null && key != null) {
                val resourceId = getCurrentResourceFromCache(key)
                if (resourceId != null) {
                    bitmapCachesManager.putInBitmapPool(bitmap)
                    request.onSuccess(resourceId)
                    return@executeImageTask
                }
            }

            @Suppress("ThreadSafety") // executeImageTask runs this block on the resource executor.
            compressAndCacheBitmap(
                drawable = null,
                bitmap = bitmap,
                customResourceIdCacheKey = key,
                resolveResourceCallback = object : ResolveResourceCallback {
                    override fun onResolved(resourceId: String, resourceData: ByteArray) {
                        resourceItemCreationHandler.queueItem(resourceId, resourceData)
                        request.onSuccess(resourceId)
                    }

                    override fun onFailed() {
                        request.onFailure()
                    }
                }
            )
        }
    }

    @MainThread
    internal fun resolveResourceIdFromDrawable(
        resources: Resources,
        displayMetrics: DisplayMetrics,
        originalDrawable: Drawable,
        drawableCopier: DrawableCopier,
        drawableWidth: Int,
        drawableHeight: Int,
        customResourceIdCacheKey: String?,
        resourceResolverCallback: ResourceResolverCallback
    ) {
        val resourceKey =
            customResourceIdCacheKey ?: bitmapCachesManager.generateResourceKeyFromDrawable(originalDrawable)
        val resourceId = getCurrentResourceFromCache(resourceKey)

        if (resourceId != null) {
            // if we got here it means we saw the bitmap before,
            // so we don't need to send the resource again
            resourceResolverCallback.onSuccess(resourceId)
            return
        }

        // Queued work holds a drawable attached to a view weakly, so work for a drawable the application has since
        // replaced is skipped, unless the copier itself holds the drawable or its view, and it reserves nothing. A
        // detached drawable, such as one a custom mapper creates for the capture, or the child of one, has nothing else
        // holding it, so it is held strongly and reserves the bitmaps it holds, and the number of those held is limited.
        val isAttached = isAttachedToView(originalDrawable)
        // The worker reads the drawable when it starts, so a capture joins queued work only until then, and only when
        // the work holds and copies the same drawable the same way, at the same size.
        val request = pendingImageRequests.start(
            key = CaptureKey.OfDrawable(
                drawable = originalDrawable,
                copier = drawableCopier,
                resources = resources,
                displayMetrics = displayMetrics,
                width = drawableWidth,
                height = drawableHeight,
                customResourceIdCacheKey = customResourceIdCacheKey,
                holdsDrawableStrongly = !isAttached
            ),
            reservedBytes = 0L,
            bitmaps = if (isAttached) emptySet() else heldBitmapsOf(originalDrawable),
            callback = resourceResolverCallback,
            findPublishedResource = { getCurrentResourceFromCache(resourceKey) }
        ) ?: return
        val drawableReference = if (isAttached) {
            drawableReferenceFactory(originalDrawable)
        } else {
            null
        }
        val detachedDrawable = if (drawableReference == null) originalDrawable else null

        // do in the background
        executeImageTask(request) {
            request.begin()
            val capturedDrawable = drawableReference?.get() ?: detachedDrawable
            if (capturedDrawable == null) {
                request.onFailure()
                return@executeImageTask
            }

            // Copy the drawable on work thread in order to avoid the new MaterialShapeDrawable
            // instance to reuse the singleton of `ShapeAppearancePathProvider` from main thread,
            // causing UI thread drawing crash.
            val copiedDrawable = copyDrawable(drawableCopier, capturedDrawable, resources)
            if (copiedDrawable == null) {
                request.onFailure()
                return@executeImageTask
            }

            val bitmapFromDrawable = capturableDrawableBitmap(copiedDrawable)

            @Suppress("ThreadSafety") // This task runs on the resource executor.
            createBitmapFromDrawable(
                drawable = capturedDrawable,
                copiedDrawable = copiedDrawable,
                drawableWidth = drawableWidth,
                drawableHeight = drawableHeight,
                displayMetrics = displayMetrics,
                bitmapFromDrawable = bitmapFromDrawable,
                customResourceIdCacheKey = customResourceIdCacheKey,
                resolveResourceCallback = object : ResolveResourceCallback {
                    override fun onResolved(resourceId: String, resourceData: ByteArray) {
                        resourceItemCreationHandler.queueItem(resourceId, resourceData)
                        request.onSuccess(resourceId)
                    }

                    override fun onFailed() {
                        request.onFailure()
                    }
                }
            )
        }
    }

    // endregion

    // region private

    @WorkerThread
    private fun createBitmapFromDrawable(
        drawable: Drawable,
        copiedDrawable: Drawable,
        drawableWidth: Int,
        drawableHeight: Int,
        displayMetrics: DisplayMetrics,
        bitmapFromDrawable: Bitmap?,
        customResourceIdCacheKey: String?,
        resolveResourceCallback: ResolveResourceCallback
    ) {
        val isHandled = if (bitmapFromDrawable != null) {
            tryToGetBitmapFromBitmapDrawable(
                drawable = drawable,
                bitmapFromDrawable = bitmapFromDrawable,
                customResourceIdCacheKey = customResourceIdCacheKey,
                resolveResourceCallback = resolveResourceCallback
            )
        } else {
            false
        }
        if (isHandled) return

        if (cannotDrawIntoRaster(copiedDrawable)) {
            resolveResourceCallback.onFailed()
        } else {
            tryToDrawNewBitmap(
                originalDrawable = drawable,
                copiedDrawable = copiedDrawable,
                drawableWidth = drawableWidth,
                drawableHeight = drawableHeight,
                displayMetrics = displayMetrics,
                customResourceIdCacheKey = customResourceIdCacheKey,
                resolveResourceCallback = resolveResourceCallback
            )
        }
    }

    @WorkerThread
    private fun resolveBitmapHash(
        compressedBitmapBytes: ByteArray,
        resolveResourceCallback: ResolveResourceCallback
    ) {
        // failed to get image data
        if (compressedBitmapBytes.isEmpty()) {
            // we are already logging the failure in webpImageCompression
            resolveResourceCallback.onFailed()
            return
        }

        val resourceId = md5HashGenerator.generate(compressedBitmapBytes)

        // failed to resolve bitmap identifier
        if (resourceId == null) {
            // logging md5 generation failures inside md5HashGenerator
            resolveResourceCallback.onFailed()
            return
        }
        resolveResourceCallback.onResolved(resourceId, compressedBitmapBytes)
    }

    @Suppress("ReturnCount")
    @WorkerThread
    private fun resolveResourceHash(
        drawable: Drawable?,
        bitmap: Bitmap,
        compressedBitmapBytes: ByteArray,
        shouldCacheBitmap: Boolean,
        customResourceIdCacheKey: String?,
        resolveResourceCallback: ResolveResourceCallback
    ) {
        // A bitmap the pool can reuse goes back to it whether or not the resource resolves, before the capture
        // completes and returns its budget.
        if (shouldCacheBitmap) {
            bitmapCachesManager.putInBitmapPool(bitmap)
        }

        // failed to get image data
        if (compressedBitmapBytes.isEmpty()) {
            // we are already logging the failure in webpImageCompression
            resolveResourceCallback.onFailed()
            return
        }

        val resourceId = md5HashGenerator.generate(compressedBitmapBytes)

        // failed to resolve bitmap identifier
        if (resourceId == null) {
            // logging md5 generation failures inside md5HashGenerator
            resolveResourceCallback.onFailed()
            return
        }

        cacheResourceId(
            resourceId = resourceId,
            customResourceIdCacheKey = customResourceIdCacheKey,
            drawable = drawable
        )

        resolveResourceCallback.onResolved(resourceId, compressedBitmapBytes)
    }

    private fun cacheResourceId(
        resourceId: String,
        customResourceIdCacheKey: String?,
        drawable: Drawable?
    ) {
        val key = customResourceIdCacheKey
            ?: generateKey(drawable)
            ?: return

        bitmapCachesManager.putInResourceCache(key, resourceId)
    }

    @WorkerThread
    private fun tryToDrawNewBitmap(
        originalDrawable: Drawable,
        copiedDrawable: Drawable,
        drawableWidth: Int,
        drawableHeight: Int,
        displayMetrics: DisplayMetrics,
        customResourceIdCacheKey: String?,
        resolveResourceCallback: ResolveResourceCallback
    ) {
        drawableUtils.createBitmapOfApproxSizeFromDrawable(
            drawable = copiedDrawable,
            drawableWidth = drawableWidth,
            drawableHeight = drawableHeight,
            displayMetrics = displayMetrics,
            bitmapCreationCallback = object : BitmapCreationCallback {
                @WorkerThread
                override fun onReady(bitmap: Bitmap) {
                    compressAndCacheBitmap(
                        drawable = originalDrawable,
                        bitmap = bitmap,
                        customResourceIdCacheKey = customResourceIdCacheKey,
                        resolveResourceCallback = resolveResourceCallback
                    )
                }

                @WorkerThread
                override fun onFailure() {
                    resolveResourceCallback.onFailed()
                }
            }
        )
    }

    @WorkerThread
    private fun compressAndCacheBitmap(
        drawable: Drawable?,
        bitmap: Bitmap,
        customResourceIdCacheKey: String?,
        resolveResourceCallback: ResolveResourceCallback
    ) {
        resolveResourceHash(
            drawable = drawable,
            bitmap = bitmap,
            compressedBitmapBytes = webPImageCompression.compressBitmap(bitmap),
            shouldCacheBitmap = true,
            customResourceIdCacheKey = customResourceIdCacheKey,
            resolveResourceCallback = resolveResourceCallback
        )
    }

    @WorkerThread
    private fun getResourceIdFromBitmap(bitmap: Bitmap, resourceResolverCallback: ResourceResolverCallback) {
        if (bitmap.config == Bitmap.Config.ALPHA_8) {
            getResourceIdFromAlpha8Bitmap(bitmap, resourceResolverCallback)
        } else {
            getResourceIdFromRegularBitmap(bitmap, resourceResolverCallback)
        }
    }

    @WorkerThread
    @Suppress("ReturnCount")
    private fun getResourceIdFromAlpha8Bitmap(
        bitmap: Bitmap,
        resourceResolverCallback: ResourceResolverCallback
    ) {
        // Generate cache key once and reuse for both lookup and storage
        val cacheKey = alpha8ResourceCache.generateKey(bitmap)

        if (cacheKey != null) {
            val cachedResourceId = alpha8ResourceCache.get(cacheKey)
            if (cachedResourceId != null && isResourceIdCurrent(cachedResourceId)) {
                resourceResolverCallback.onSuccess(cachedResourceId)
                return
            }
        }

        val convertedBitmap = alpha8BitmapConverter.convertAlpha8BitmapToArgb8888(bitmap)
        if (convertedBitmap == null) {
            resourceResolverCallback.onFailure()
            return
        }

        val compressedBitmapBytes = webPImageCompression.compressBitmap(convertedBitmap)
        convertedBitmap.recycle()

        if (compressedBitmapBytes.isEmpty()) {
            resourceResolverCallback.onFailure()
            return
        }

        resolveBitmapHash(
            compressedBitmapBytes = compressedBitmapBytes,
            resolveResourceCallback = object : ResolveResourceCallback {
                override fun onResolved(resourceId: String, resourceData: ByteArray) {
                    if (cacheKey != null) {
                        alpha8ResourceCache.put(cacheKey, resourceId)
                    }
                    resourceItemCreationHandler.queueItem(resourceId, resourceData)
                    resourceResolverCallback.onSuccess(resourceId)
                }

                override fun onFailed() {
                    resourceResolverCallback.onFailure()
                }
            }
        )
    }

    @WorkerThread
    private fun getResourceIdFromRegularBitmap(
        bitmap: Bitmap,
        resourceResolverCallback: ResourceResolverCallback
    ) {
        val compressedBitmapBytes = webPImageCompression.compressBitmap(bitmap)

        if (compressedBitmapBytes.isEmpty()) {
            resourceResolverCallback.onFailure()
            return
        }

        resolveBitmapHash(
            compressedBitmapBytes = compressedBitmapBytes,
            resolveResourceCallback = object : ResolveResourceCallback {
                override fun onResolved(resourceId: String, resourceData: ByteArray) {
                    resourceItemCreationHandler.queueItem(resourceId, resourceData)
                    resourceResolverCallback.onSuccess(resourceId)
                }

                override fun onFailed() {
                    resourceResolverCallback.onFailure()
                }
            }
        )
    }

    @WorkerThread
    @Suppress("ReturnCount")
    private fun tryToGetBitmapFromBitmapDrawable(
        drawable: Drawable,
        bitmapFromDrawable: Bitmap,
        customResourceIdCacheKey: String?,
        resolveResourceCallback: ResolveResourceCallback
    ): Boolean {
        val isScaledHardware = reservationEstimator.isHardwareBitmap(bitmapFromDrawable) &&
            reservationEstimator.isScaledDown(bitmapFromDrawable, reservationEstimator.argbBytes(bitmapFromDrawable))
        val isOwnedCopy = isScaledHardware ||
            reservationEstimator.isUnpremultiplied(bitmapFromDrawable) ||
            bitmapCopier.isRgbaF16Bitmap(bitmapFromDrawable)
        val scaledBitmap = bitmapCopier.scaleDrawableBitmap(bitmapFromDrawable, isScaledHardware) ?: return false

        val compressedBitmapBytes = webPImageCompression.compressBitmap(scaledBitmap)

        // failed to get byteArray potentially because the bitmap was recycled before imageCompression
        if (compressedBitmapBytes.isEmpty()) {
            if (scaledBitmap !== bitmapFromDrawable) scaledBitmap.recycle()
            return false
        }

        /**
         * Check whether the scaled bitmap is the same as the original.
         * Since Bitmap.createScaledBitmap returns an immutable original bitmap itself if the
         * requested dimensions match the dimensions of the original
         * Add a specific check for isRecycled, because getting width/height from a recycled bitmap
         * is undefined behavior. A copy read back, drawn on the GPU or converted to ARGB_8888 is released instead.
         */
        val shouldCacheBitmap = !isOwnedCopy && !bitmapFromDrawable.isRecycled && (
            scaledBitmap.width < bitmapFromDrawable.width ||
                scaledBitmap.height < bitmapFromDrawable.height
            )

        // A copy made here and not kept by the pool is released before the capture completes and returns its budget.
        var resolvedResource: Pair<String, ByteArray>? = null
        try {
            resolveResourceHash(
                drawable = drawable,
                bitmap = scaledBitmap,
                compressedBitmapBytes = compressedBitmapBytes,
                shouldCacheBitmap = shouldCacheBitmap,
                customResourceIdCacheKey = customResourceIdCacheKey,
                resolveResourceCallback = object : ResolveResourceCallback {
                    override fun onResolved(resourceId: String, resourceData: ByteArray) {
                        resolvedResource = resourceId to resourceData
                    }

                    override fun onFailed() {}
                }
            )
        } finally {
            if (scaledBitmap !== bitmapFromDrawable && !shouldCacheBitmap) scaledBitmap.recycle()
        }
        val resource = resolvedResource
        if (resource == null) {
            resolveResourceCallback.onFailed()
        } else {
            resolveResourceCallback.onResolved(resource.first, resource.second)
        }
        return true
    }

    private fun getCurrentResourceFromCache(key: String): String? =
        bitmapCachesManager.getFromResourceCache(key)?.takeIf { isResourceIdCurrent(it) }

    private fun generateKey(drawable: Drawable?): String? {
        return if (drawable != null) {
            bitmapCachesManager.generateResourceKeyFromDrawable(drawable)
        } else {
            null
        }
    }

    private fun reserveImageWork(request: ResourceResolverCallback): ImageWorkExecutor.Reservation? {
        val reservation = imageWorkOwner.reserve()
        if (reservation == null) {
            if (imageWorkExecutor.isShutdown) request.onFailure() else request.defer()
        }
        return reservation
    }

    private fun executeImageTask(
        request: PendingImageRequests.Request,
        reservation: ImageWorkExecutor.Reservation? = null,
        onCancelled: () -> Unit = {},
        action: () -> Unit
    ) {
        val admitted = reservation ?: reserveImageWork(request) ?: return
        try {
            admitted.execute(
                action = task@{
                    if (request.stopJoiningIfObsolete()) {
                        try { onCancelled() } finally { request.onFailure() }
                        return@task
                    }
                    var isHandedOff = false
                    try {
                        action()
                        isHandedOff = true
                    } finally {
                        // An escaping throwable must not leave captures waiting forever; it still propagates.
                        if (!isHandedOff) request.onFailure()
                    }
                },
                onCancelled = {
                    try { onCancelled() } finally { request.onFailure() }
                }
            )
        } catch (e: RejectedExecutionException) {
            logger.log(
                InternalLogger.Level.ERROR,
                listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
                { RESOURCE_TASK_REJECTED },
                e
            )
        }
    }

    // A copier can be application code, whose exceptions are unknown, so one that throws fails the capture.
    @Suppress("TooGenericExceptionCaught")
    private fun copyDrawable(drawableCopier: DrawableCopier, drawable: Drawable, resources: Resources): Drawable? {
        return try {
            drawableCopier.copy(drawable, resources)
        } catch (e: Exception) {
            logger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.USER,
                { DRAWABLE_COPY_FAILED },
                e,
                onlyOnce = true
            )
            null
        }
    }

    private fun copyBitmap(bitmap: Bitmap, config: Bitmap.Config): Bitmap? {
        return try {
            bitmap.copy(config, false)
        } catch (e: IllegalArgumentException) {
            logCopyFailure(e)
            null
        } catch (e: IllegalStateException) {
            // The application can recycle its bitmap from another thread.
            logCopyFailure(e)
            null
        }
    }

    private fun logCopyFailure(error: RuntimeException) {
        logger.log(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            { BITMAP_COPY_FAILED },
            error,
            onlyOnce = true
        )
    }

    // Every pixel is hashed, with the size, since two sizes with the same pixel count can hold the same bytes.
    @WorkerThread
    private fun generatePixelsKey(bitmap: Bitmap): String? {
        // The buffer holds byteCount bytes, and PathUtils has just drawn into this software ARGB_8888 bitmap, which the
        // pool does not recycle while it is checked out, so it is neither too large for the buffer, recycled nor a
        // hardware bitmap. An allocated buffer has a writable backing array.
        @Suppress("UnsafeThirdPartyFunctionCall")
        val pixels = ByteBuffer.allocate(bitmap.byteCount).also { bitmap.copyPixelsToBuffer(it) }.array()
        return md5HashGenerator.generate(pixels)?.let { hash ->
            "$PATH_KEY_PREFIX$hash-${bitmap.width}x${bitmap.height}"
        }
    }

    // A copier can be application code, whose exceptions are unknown, so one that throws fails the capture.
    @Suppress("TooGenericExceptionCaught")
    private fun copyDrawable(drawableCopier: DrawableCopier, drawable: Drawable, resources: Resources): Drawable? {
        return try {
            drawableCopier.copy(drawable, resources)
        } catch (e: Exception) {
            logger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.USER,
                { DRAWABLE_COPY_FAILED },
                e,
                onlyOnce = true
            )
            null
        }
    }

    // Every bitmap the SDK owns for the capture is released before the request completes and returns its budget.
    @WorkerThread
    private fun processCapturedBitmap(
        capturedBitmap: CapturedBitmap,
        resourceKey: String,
        request: ResourceResolverCallback
    ) {
        var resolvedResourceId: String? = null
        val preparedBitmap = capturedBitmap.prepare()
        try {
            preparedBitmap?.let { bitmap ->
                getResourceIdFromBitmap(
                    bitmap,
                    object : ResourceResolverCallback {
                        override fun onSuccess(resourceId: String) {
                            resolvedResourceId = resourceId
                        }

                        override fun onFailure() {}
                    }
                )
            }
        } finally {
            preparedBitmap?.recycle()
        }
        val resourceId = resolvedResourceId
        if (resourceId == null) {
            request.onFailure()
        } else {
            bitmapCachesManager.putInResourceCache(resourceKey, resourceId)
            request.onSuccess(resourceId)
        }
    }

    // Changing the pixels of a bitmap changes its generation, but changing its alpha flags or color space, which affect
    // how it is drawn and encoded, does not, so the key holds them too to identify this exact image.
    private fun generateBitmapKey(bitmap: Bitmap, contentSignature: Long?): String {
        val identity = if (contentSignature == null) {
            "${System.identityHashCode(bitmap)}-${bitmap.generationId}"
        } else {
            "content-$contentSignature"
        }
        return "$BITMAP_KEY_PREFIX$identity-" +
            "${bitmap.width}x${bitmap.height}-${bitmap.config}-${bitmap.hasAlpha()}-${bitmap.isPremultiplied}-" +
            "${colorSpaceKey(bitmap)}"
    }

    // Every custom color space has the same id, so the color space is compared by value. Reading it throws when the
    // application recycles its bitmap from another thread meanwhile, which the copy then reports.
    @Suppress("SwallowedException")
    private fun colorSpaceKey(bitmap: Bitmap): Int? {
        if (!buildSdkVersionProvider.isAtLeastO) return null
        return try {
            bitmap.colorSpace?.hashCode()
        } catch (e: IllegalStateException) {
            null
        }
    }

    // A bitmap drawable's bitmap, including one a custom copier returns, is captured directly unless a full-size
    // operation on it alone would exceed the budget, and then takes the raster fallback.
    private fun capturableDrawableBitmap(copiedDrawable: Drawable): Bitmap? {
        if (copiedDrawable !is BitmapDrawable || !shouldUseDrawableBitmap(copiedDrawable)) return null
        val bitmap = copiedDrawable.bitmap // cannot be null - we already checked in shouldUseDrawableBitmap
        return if (reservationEstimator.isDrawableBitmapTooLargeToCapture(bitmap)) null else bitmap
    }

    // A software Canvas cannot draw a recycled bitmap or a hardware one, nor, outside a tiling shader, one with
    // unpremultiplied alpha, so a bitmap drawable with such a bitmap would fail to draw into a raster too.
    private fun cannotDrawIntoRaster(drawable: Drawable): Boolean {
        val bitmapDrawable = drawable as? BitmapDrawable
        val bitmap = bitmapDrawable?.bitmap
        val isTiled = bitmapDrawable?.tileModeX != null || bitmapDrawable?.tileModeY != null
        return bitmap != null && (
            bitmap.isRecycled ||
                reservationEstimator.isHardwareBitmap(bitmap) ||
                (!isTiled && reservationEstimator.isUnpremultiplied(bitmap))
            )
    }

    private fun shouldUseDrawableBitmap(drawable: BitmapDrawable): Boolean {
        return drawable.bitmap != null &&
            !drawable.bitmap.isRecycled &&
            drawable.bitmap.width > 0 &&
            drawable.bitmap.height > 0
    }

    // The bitmaps a detached drawable holds when its capture is admitted, which its capture keeps alive while it waits:
    // its own when it is a bitmap drawable, and those of the wrappers and layers in it and of the state a container has
    // selected, nearest first. Other drawables, such as the other states of a container, a nine-patch or a custom
    // drawable, are not walked, nor are those past the first [MAX_WALKED_DRAWABLES] entered, so the bitmaps they hold
    // are limited only by the number of detached drawables held.
    private fun heldBitmapsOf(drawable: Drawable): Set<Bitmap> {
        val bitmaps = mutableSetOf<Bitmap>()
        val pending = ArrayDeque<Drawable>()
        pending.add(drawable)
        var remainingDrawables = MAX_WALKED_DRAWABLES
        while (remainingDrawables > 0) {
            val current = pending.removeFirstOrNull() ?: break
            remainingDrawables--
            when (current) {
                is BitmapDrawable -> {
                    val bitmap = current.bitmap
                    if (bitmap != null && !bitmap.isRecycled) bitmaps.add(bitmap)
                }
                is DrawableContainer -> enqueue(pending, current.current)
                is DrawableWrapper -> enqueue(pending, current.drawable)
                is LayerDrawable -> repeat(current.numberOfLayers) { index ->
                    @Suppress("UnsafeThirdPartyFunctionCall") // The index is within the layers.
                    enqueue(pending, current.getDrawable(index))
                }
            }
        }
        return bitmaps
    }

    // No more drawables are queued than the walk can still enter.
    private fun enqueue(pending: ArrayDeque<Drawable>, drawable: Drawable?) {
        if (drawable != null && pending.size < MAX_WALKED_DRAWABLES) pending.add(drawable)
    }

    // A wrapper such as a LayerDrawable or an InsetDrawable is the callback of the drawables it holds, and the drawable
    // captured can be one of those, so a drawable is attached to a view only when its callbacks, followed through the
    // drawables holding it, end at a view.
    private fun isAttachedToView(drawable: Drawable): Boolean {
        var callback = drawable.callback
        var depth = 0
        while (callback is Drawable && depth < MAX_WRAPPER_DEPTH) {
            callback = callback.callback
            depth++
        }
        return callback is View
    }

    // endregion

    internal interface BitmapCreationCallback {

        @WorkerThread
        fun onReady(bitmap: Bitmap)

        @WorkerThread
        fun onFailure()
    }

    // endregion

    internal companion object {
        // The walk for the bitmaps a detached drawable holds enters at most this many drawables, so that one that holds
        // itself, or shares drawables between its layers, which are entered again for each of them, ends the walk.
        internal const val MAX_WALKED_DRAWABLES = 256

        private const val THREAD_POOL_MAX_KEEP_ALIVE_MS = 5000L
        private const val CORE_DEFAULT_POOL_SIZE = 1
        private const val RESOURCE_RESOLVER_ALIAS = "resolveResourceId"
        private const val RESOURCE_TASK_REJECTED = "Unable to schedule $RESOURCE_RESOLVER_ALIAS task on the executor"
        private const val DRAWABLE_COPY_FAILED = "Unable to copy a drawable for Session Replay"

        // Deeper wrapper chains, or a cycle of callbacks, are treated as detached, which holds the drawable strongly.
        private const val MAX_WRAPPER_DEPTH = 16

        // Built-in drawable keys hold only digits, dashes and drawable states, so they never start with this prefix,
        // and only a custom key made to imitate a bitmap key could.
        private const val BITMAP_KEY_PREFIX = "bitmap-"

        // Keeps the keys of drawn paths apart from drawable and bitmap keys in the shared resource cache.
        private const val PATH_KEY_PREFIX = "path-"

        // With an unbounded queue only the core thread ever runs, so captures are processed one at a time, which the
        // reservations in PendingImageRequests rely on.
        @Suppress("UnsafeThirdPartyFunctionCall") // all parameters are non-negative and queue is not null
        private val THREADPOOL_EXECUTOR = ImageWorkExecutor(
            ThreadPoolExecutor(
                CORE_DEFAULT_POOL_SIZE,
                CORE_DEFAULT_POOL_SIZE,
                THREAD_POOL_MAX_KEEP_ALIVE_MS,
                TimeUnit.MILLISECONDS,
                LinkedBlockingDeque(ImageWorkExecutor.MAX_IMAGE_WORK)
            )
        )
    }
}
