/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

import android.graphics.Bitmap
import androidx.annotation.UiThread
import androidx.collection.LruCache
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

    private val cache = object : LruCache<CacheKey, CachedSnapshot>(maxCacheBytes.coerceAtLeast(1)) {
        override fun sizeOf(key: CacheKey, value: CachedSnapshot): Int = value.sizeBytes

        override fun entryRemoved(
            evicted: Boolean,
            key: CacheKey,
            oldValue: CachedSnapshot,
            newValue: CachedSnapshot?
        ) {
            stateObserver.clear(oldValue.dependencies)
        }
    }

    // Larger snapshots would not stay cached, so they would be redrawn on the main thread at every capture.
    private val maxSnapshotBytes = maxCacheBytes / MIN_CACHED_SNAPSHOTS

    /**
     * Draws [painter] into a new ARGB_8888 bitmap, reusing the previous snapshot while its inputs
     * are unchanged.
     * @return The snapshot, or null if [mask] is unusable, [drawSize] is empty or above the
     * snapshot budget, or the painter cannot be drawn
     */
    @UiThread
    fun snapshot(
        mask: Bitmap,
        painter: Painter,
        layoutInfo: LayoutInfo,
        drawSize: Size,
        alpha: Float,
        colorFilter: ColorFilter?,
        internalLogger: InternalLogger
    ): Bitmap? {
        if (!isUsable(mask) || !isWithinBudget(drawSize)) {
            return null
        }

        return try {
            // VectorPainter tracks content through Snapshot state; its mask also changes with draw size.
            val generationId = if (painter is VectorPainter) null else mask.generationId
            val key = CacheKey(
                painterId = System.identityHashCode(painter),
                bitmapId = System.identityHashCode(mask),
                generationId = generationId,
                drawSize = drawSize,
                alpha = alpha,
                colorFilter = colorFilter,
                density = layoutInfo.density.density,
                fontScale = layoutInfo.density.fontScale,
                layoutDirection = layoutInfo.layoutDirection
            )
            cache.get(key)?.takeIf { it.isValidFor(painter, mask) }?.bitmap
                ?: createSnapshot(key, mask, painter, internalLogger)
        } catch (e: IllegalStateException) {
            onDrawingFailure(null, e, internalLogger)
        } catch (e: IllegalArgumentException) {
            onDrawingFailure(null, e, internalLogger)
        }
    }

    private fun isUsable(mask: Bitmap): Boolean = !mask.isRecycled && mask.width > 0 && mask.height > 0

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
            startObservingState()
            stateObserver.observeReads(dependencies, onStateChanged) {
                CanvasDrawScope().draw(Density(key.density, key.fontScale), key.layoutDirection, canvas, key.drawSize) {
                    with(painter) { draw(key.drawSize, alpha = key.alpha, colorFilter = key.colorFilter) }
                }
            }
            rememberSnapshot(key, source, painter, target, dependencies)
            // Evicted snapshots are not recycled: a resource encoder may still be reading them.
            target
        } catch (e: IllegalStateException) {
            stateObserver.clear(dependencies)
            onDrawingFailure(snapshot, e, internalLogger)
        } catch (e: IllegalArgumentException) {
            stateObserver.clear(dependencies)
            onDrawingFailure(snapshot, e, internalLogger)
        }
    }

    private fun startObservingState() {
        if (!isObservingState) {
            stateObserver.start()
            stateObserver.stopWhenCollected(WeakReference(this))
            isObservingState = true
        }
    }

    private fun rememberSnapshot(
        key: CacheKey,
        source: Bitmap,
        painter: Painter,
        target: Bitmap,
        dependencies: StateDependencies
    ) {
        cache.put(
            key,
            CachedSnapshot(
                WeakReference(painter),
                WeakReference(source),
                target,
                dependencies,
                target.allocationByteCount.coerceAtLeast(MIN_ENTRY_BYTES)
            )
        )
    }

    private fun onDrawingFailure(
        snapshot: Bitmap?,
        exception: RuntimeException,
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
    }
}

// Compose keeps a started observer, and the states it observed, in a process-wide list until it is stopped.
// Nothing tells the owner that recording ended, so stop the observer on the first snapshot apply after the
// owner has been garbage collected. The callback must not reference the owner.
internal fun SnapshotStateObserver.stopWhenCollected(owner: WeakReference<*>) {
    val observer = this
    val registration = AtomicReference<ObserverHandle>()
    registration.set(
        Snapshot.registerApplyObserver { _, _ ->
            if (owner.get() == null) {
                observer.stop()
                registration.get()?.dispose()
            }
        }
    )
}
