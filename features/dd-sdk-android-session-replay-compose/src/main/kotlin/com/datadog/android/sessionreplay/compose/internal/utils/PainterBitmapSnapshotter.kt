/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import androidx.annotation.UiThread
import androidx.compose.runtime.snapshots.ObserverHandle
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.datadog.android.api.InternalLogger
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil

internal class PainterBitmapSnapshotter(
    maxCacheBytes: Int = MAX_CACHE_BYTES,
    // Invalidate on state writes rather than comparing values: since Compose 1.10, VectorPainter
    // signals content changes by writing Unit to a neverEqualPolicy state.
    private val stateObserver: SnapshotStateObserver = SnapshotStateObserver { notify -> notify() }
) {
    private val onStateChanged: (StateDependencies) -> Unit = { it.isChanged = true }
    private var isObservingState = false
    private var isListeningToMemory = false
    private val cacheBytes = maxCacheBytes.coerceAtLeast(1)

    private val cache = ScanAwareCache<CacheKey, CachedSnapshot>(
        maxSize = cacheBytes,
        sizeOf = { it.sizeBytes },
        onRemoved = { stateObserver.clear(it.dependencies) }
    )

    // Larger snapshots would not stay cached, so they would be redrawn on the main thread at every capture.
    private val maxSnapshotBytes = maxCacheBytes / MIN_CACHED_SNAPSHOTS

    /**
     * Trims the cache when the system runs low on memory, until this snapshotter is garbage collected.
     * Does nothing once it is registered.
     */
    @UiThread
    fun registerMemoryCallbacks(applicationContext: Context, internalLogger: InternalLogger) {
        if (!isListeningToMemory) {
            applicationContext.registerComponentCallbacks(
                SnapshotMemoryCallbacks(applicationContext, WeakReference(this), internalLogger)
            )
            isListeningToMemory = true
        }
    }

    // The levels and the share of the cache they keep match the caches of the Session Replay module.
    // Some levels are no longer sent after API 34, but older versions still send them.
    @UiThread
    @Suppress("DEPRECATION")
    fun trimMemory(level: Int) {
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> cache.trimToSize(shareOfCache(MODERATE_PERCENT))
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> cache.trimToSize(shareOfCache(LOW_PERCENT))
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> Unit
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> cache.trimToSize(0)
            else -> cache.trimToSize(0)
        }
    }

    private fun shareOfCache(percent: Int): Int = (cacheBytes.toLong() * percent / PERCENT_DENOMINATOR).toInt()

    /**
     * Draws [painter] into a new ARGB_8888 bitmap, reusing the previous snapshot while its inputs
     * are unchanged.
     * @return The snapshot, or null if [source] is unusable, [drawSize] is empty or above the
     * snapshot budget, or the painter cannot be drawn
     */
    @UiThread
    fun snapshot(
        source: Bitmap,
        painter: Painter,
        layoutInfo: LayoutInfo,
        drawSize: Size,
        alpha: Float,
        colorFilter: ColorFilter?,
        internalLogger: InternalLogger
    ): Bitmap? {
        if (!isUsable(source) || !isWithinBudget(drawSize)) {
            return null
        }

        return try {
            // VectorPainter tracks content through Snapshot state; its bitmap also changes with draw size.
            val generationId = if (painter is VectorPainter) null else source.generationId
            val key = CacheKey(
                painterId = System.identityHashCode(painter),
                bitmapId = System.identityHashCode(source),
                generationId = generationId,
                drawSize = drawSize,
                alpha = alpha,
                colorFilter = colorFilter,
                density = layoutInfo.density.density,
                fontScale = layoutInfo.density.fontScale,
                layoutDirection = layoutInfo.layoutDirection
            )
            cache.get(key)?.takeIf { it.isValidFor(painter, source) }?.bitmap
                ?: createSnapshot(key, source, painter, internalLogger)
        } catch (e: IllegalStateException) {
            onDrawingFailure(null, e, internalLogger)
        } catch (e: IllegalArgumentException) {
            onDrawingFailure(null, e, internalLogger)
        }
    }

    private fun isUsable(source: Bitmap): Boolean = !source.isRecycled && source.width > 0 && source.height > 0

    private fun isWithinBudget(size: Size): Boolean {
        val finite = size.width.isFinite() && size.height.isFinite()
        val positive = size.width > 0f && size.height > 0f
        return finite && positive && ceil(size.width) * ceil(size.height) * ARGB_8888_BYTES <= maxSnapshotBytes
    }

    private fun createSnapshot(
        key: CacheKey,
        source: Bitmap,
        painter: Painter,
        internalLogger: InternalLogger
    ): Bitmap? {
        var snapshot: Bitmap? = null
        val dependencies = StateDependencies()
        return try {
            val target = Bitmap.createBitmap(
                ceil(key.drawSize.width).toInt(),
                ceil(key.drawSize.height).toInt(),
                Bitmap.Config.ARGB_8888
            )
            snapshot = target
            val canvas = Canvas(target.asImageBitmap())
            if (!startObservingState(internalLogger)) {
                target.recycle()
                return null
            }
            stateObserver.observeReads(dependencies, onStateChanged) {
                CanvasDrawScope().draw(Density(key.density, key.fontScale), key.layoutDirection, canvas, key.drawSize) {
                    with(painter) { draw(key.drawSize, alpha = key.alpha, colorFilter = key.colorFilter) }
                }
            }
            if (!rememberSnapshot(key, source, painter, target, dependencies)) {
                // The cache has no room for it, so it is drawn again at the next capture.
                stateObserver.clear(dependencies)
            }
            // Evicted snapshots are not recycled: a resource encoder may still be reading them.
            target
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            // The exceptions that Compose and the framework throw here are not documented.
            stateObserver.clear(dependencies)
            onDrawingFailure(snapshot, e, internalLogger)
        }
    }

    private fun startObservingState(internalLogger: InternalLogger): Boolean {
        if (!isObservingState) {
            isObservingState = stateObserver.startUntilCollected(WeakReference(this), internalLogger)
        }
        return isObservingState
    }

    private fun rememberSnapshot(
        key: CacheKey,
        source: Bitmap,
        painter: Painter,
        target: Bitmap,
        dependencies: StateDependencies
    ): Boolean = cache.put(
        key,
        CachedSnapshot(
            WeakReference(painter),
            WeakReference(source),
            target,
            dependencies,
            target.allocationByteCount.coerceAtLeast(MIN_ENTRY_BYTES)
        )
    )

    private fun onDrawingFailure(
        snapshot: Bitmap?,
        exception: Exception,
        internalLogger: InternalLogger
    ): Bitmap? {
        snapshot?.recycle()
        internalLogger.log(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            { "Failed to snapshot Compose painter" },
            exception,
            onlyOnce = true
        )
        return null
    }

    private data class CacheKey(
        val painterId: Int,
        val bitmapId: Int,
        val generationId: Int?,
        val drawSize: Size,
        val alpha: Float,
        val colorFilter: ColorFilter?,
        val density: Float,
        val fontScale: Float,
        val layoutDirection: LayoutDirection
    )

    private class CachedSnapshot(
        val painter: WeakReference<Painter>,
        val source: WeakReference<Bitmap>,
        val bitmap: Bitmap,
        val dependencies: StateDependencies,
        val sizeBytes: Int
    ) {
        fun isValidFor(painter: Painter, source: Bitmap): Boolean {
            val sameInputs = this.painter.get() === painter && this.source.get() === source
            return sameInputs && !bitmap.isRecycled && !dependencies.isChanged
        }
    }

    // Set from the thread applying the snapshot that wrote a state read while drawing.
    private class StateDependencies {
        @Volatile
        var isChanged = false
    }

    private companion object {
        const val MAX_CACHE_BYTES = 1024 * 1024
        const val MIN_ENTRY_BYTES = 4096
        const val MIN_CACHED_SNAPSHOTS = 4
        const val ARGB_8888_BYTES = 4
        const val MODERATE_PERCENT = 75
        const val LOW_PERCENT = 50
        const val PERCENT_DENOMINATOR = 100
    }
}

// Compose keeps a started observer, and the states it observed, in a process-wide list until it is stopped.
// Nothing tells the owner that recording ended, so stop the observer on the first snapshot apply after the
// owner has been garbage collected. The callback must not reference the owner.
// Registering an apply observer first runs the ones other code registered, and they may throw. The observer is then
// left stopped, since nothing would stop it later.
internal fun SnapshotStateObserver.startUntilCollected(
    owner: WeakReference<*>,
    internalLogger: InternalLogger
): Boolean {
    val observer = this
    val registration = AtomicReference<ObserverHandle>()
    return try {
        observer.start()
        registration.set(
            Snapshot.registerApplyObserver { _, _ ->
                if (owner.get() == null) {
                    observer.stop()
                    registration.get()?.dispose()
                }
            }
        )
        true
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        observer.stop()
        internalLogger.log(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            { "Failed to observe Compose state changes" },
            e,
            onlyOnce = true
        )
        false
    }
}
