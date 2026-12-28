/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import android.graphics.Bitmap
import androidx.annotation.AnyThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.system.BuildSdkVersionProvider
import java.lang.ref.WeakReference

/**
 * Tracks the image captures waiting to be resolved and bounds the pixels they hold.
 *
 * Each capture reserves, from admission until it completes, the bitmap pixels its queued work keeps alive: its copy or
 * scaled copy or full readback of a bitmap, the buffer of a hardware bitmap it records, which is released before the
 * capture completes, or the bitmaps a drawable that is not attached to a view visibly holds, since such a drawable is
 * held until it is processed. Drawables often share their bitmaps, so an application bitmap that detached drawables
 * hold is reserved once, however many pending captures hold it, and its reservation does not keep it alive, so that a
 * bitmap a drawable has since replaced can still be freed. Captures are processed one at a time, so the working memory
 * of the one being processed, such as a raster, a conversion, a scaled copy or compression buffers, is not counted.
 * Each Session Replay instance has a budget of its own.
 *
 * New work is refused while the reservations of pending captures would exceed the budget, but a capture is always
 * admitted while no other pending capture holds pixels, so that a large image can still be captured. Each of its
 * operations is bounded instead: a full-size readback, conversion, which also holds the copy it converts, or copy is
 * skipped when it alone would exceed the budget, and any other copy or raster is at most the 10 MB drawing limit.
 *
 * What else a detached drawable holds is limited by number instead, so no more than [MAX_HELD_DRAWABLES] are held at
 * once. A drawable attached to a view is held weakly and reserves nothing.
 *
 * A capture that makes the same image the same way as queued work waits for that work instead of repeating it: one of a
 * bitmap, which is copied when the capture is admitted, until the work completes, and one of a drawable, which the
 * worker reads when it starts, only until then, so that it never shows an image older than its own snapshot. A capture
 * of an image whose resource was published since it was looked up uses that resource. Each of the captures waiting on
 * the same work receives its result even when another one's callback throws an exception.
 * Content-based joins also reserve each callback-held source raster through delivery; equal pixels can belong to
 * distinct raster objects.
 * Admission remains reserved while encoded data waits for registration, after the worker releases its copy.
 */
internal class PendingImageRequests(
    private val internalLogger: InternalLogger,
    buildSdkVersionProvider: BuildSdkVersionProvider = BuildSdkVersionProvider.DEFAULT,
    maxHeapBytes: Long = Runtime.getRuntime().maxMemory(),
    private val identityHashOf: (Bitmap) -> Int = { bitmap -> System.identityHashCode(bitmap) }
) {
    // Before API 26 bitmap pixels count against the application heap, which can be smaller than the default budget.
    internal val maxPendingBytes = if (buildSdkVersionProvider.isAtLeastO) {
        MAX_PENDING_BYTES
    } else {
        minOf(MAX_PENDING_BYTES, maxHeapBytes / HEAP_FRACTION)
    }
    private val lock = Any()
    private val joinable: MutableMap<CaptureKey, Request> = mutableMapOf()
    private var pendingBytes = 0L
    private var heldDrawables = 0

    // The reservations of the application bitmaps pending work holds, so that the pixels of each are reserved once. They
    // are grouped by the identity hash of the bitmap, and each holds its bitmap weakly and is used only for that very
    // bitmap, so bitmaps with the same hash are reserved apart and no bitmap is kept alive.
    private val bitmapReservations: MutableMap<Int, MutableList<BitmapReservation>> = mutableMapOf()

    // Bounds joins and work that does not reserve output pixels.
    private var pendingCallbacks = 0

    /**
     * Starts resolving a capture, or attaches it to the request already resolving the same [key]. The capture reserves
     * [reservedBytes] for what it makes from a bitmap, and the application [bitmaps] a drawable it holds keeps alive.
     *
     * Work for the same image can complete between the caller's cache lookup and this call, and it publishes its
     * resource before it completes, so [findPublishedResource] is checked again before a capture is refused or new work
     * is started.
     * @return the request to resolve, or null when the capture joined in-flight work, used the published resource or
     * was refused; the [callback] of a capture that used the resource or was refused has already been called.
     */
    @AnyThread
    @Suppress("CyclomaticComplexMethod") // Admission is atomic; published-resource callbacks run outside the lock.
    fun start(
        key: CaptureKey,
        reservedBytes: Long,
        bitmaps: Set<Bitmap>,
        callback: ResourceResolverCallback,
        findPublishedResource: () -> String?
    ): Request? {
        var isRefused = false
        val request = synchronized(lock) {
            val existing = joinable[key]
            when {
                pendingCallbacks >= MAX_PENDING_CALLBACKS && (reservedBytes == 0L || existing != null) -> {
                    isRefused = true
                    null
                }

                existing != null && key is CaptureKey.OfBitmapContent && isOverBudget(key, reservedBytes) -> {
                    isRefused = true
                    null
                }

                existing != null -> {
                    existing.join(callback)
                    pendingCallbacks++
                    null
                }

                isOverBudget(key, reservedBytes + unreservedByteCount(bitmaps)) -> {
                    isRefused = true
                    null
                }

                else -> {
                    pendingCallbacks++
                    pendingBytes += reservedBytes
                    val reservations = bitmaps.map { bitmap -> reserve(bitmap) }
                    if (key.holdsDrawableStrongly) heldDrawables++
                    Request(key, reservedBytes, reservations, callback).also { request -> joinable[key] = request }
                }
            }
        }
        when {
            isRefused -> {
                val publishedResourceId = findPublishedResource()
                deliver {
                    if (publishedResourceId == null) callback.defer() else callback.onSuccess(publishedResourceId)
                }
            }

            request != null -> {
                val publishedResourceId = findPublishedResource()
                if (publishedResourceId != null) {
                    request.onSuccess(publishedResourceId)
                    return null
                }
            }
        }

        return request
    }

    // A capture is always admitted while no other pending work holds pixels, so an image larger than the budget can
    // still be captured. Called with the lock held.
    private fun isOverBudget(key: CaptureKey, addedBytes: Long): Boolean {
        val isOverBytes = addedBytes > 0 && pendingBytes > 0 && pendingBytes + addedBytes > maxPendingBytes
        val isOverHeld = key.holdsDrawableStrongly && heldDrawables >= MAX_HELD_DRAWABLES
        return isOverBytes || isOverHeld
    }

    // Called with the lock held.
    private fun unreservedByteCount(bitmaps: Set<Bitmap>): Long = bitmaps.sumOf { bitmap ->
        if (reservationOf(bitmap) != null) 0L else bitmap.allocationByteCount.toLong()
    }

    // Called with the lock held.
    private fun reservationOf(bitmap: Bitmap): BitmapReservation? =
        bitmapReservations[identityHashOf(bitmap)]?.firstOrNull { reservation -> reservation.bitmap.get() === bitmap }

    // Called with the lock held.
    private fun reserve(bitmap: Bitmap): BitmapReservation {
        val existing = reservationOf(bitmap)
        if (existing != null) {
            existing.holderCount++
            return existing
        }
        val identityHash = identityHashOf(bitmap)
        return BitmapReservation(identityHash, WeakReference(bitmap), bitmap.allocationByteCount.toLong())
            .also { reservation ->
                bitmapReservations.getOrPut(identityHash) { mutableListOf() }.add(reservation)
                pendingBytes += reservation.byteCount
            }
    }

    // The requests holding a reservation release it, since its bitmap can have been freed. Called with the lock held.
    private fun release(reservation: BitmapReservation) {
        reservation.holderCount--
        if (reservation.holderCount == 0) {
            val sameHash = bitmapReservations[reservation.identityHash]
            if (sameHash != null) {
                sameHash.remove(reservation)
                if (sameHash.isEmpty()) bitmapReservations.remove(reservation.identityHash)
            }
            pendingBytes -= reservation.byteCount
        }
    }

    // A capture's callback can run application code, such as a custom mapper's job status callback.
    @Suppress("TooGenericExceptionCaught")
    private fun deliver(result: () -> Unit) {
        try {
            result()
        } catch (e: Exception) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.USER,
                { CAPTURE_CALLBACK_FAILED },
                e,
                onlyOnce = true
            )
        }
    }

    /** Completes every capture waiting on this request and releases its budget, once, whichever path ends it. */
    internal inner class Request internal constructor(
        private val key: CaptureKey,
        private val reservedBytes: Long,
        private val reservations: List<BitmapReservation>,
        callback: ResourceResolverCallback
    ) : DeferredResourceResolverCallback {
        // Guarded by the enclosing lock.
        private val callbacks = mutableListOf(callback)
        private var isCompleted = false
        private var isDelivered = false
        private var onCompletion: (() -> Unit)? = null
        private var joinedBytes = 0L

        internal fun whenComplete(callback: () -> Unit) {
            val delivered = synchronized(lock) {
                if (isDelivered) {
                    true
                } else {
                    onCompletion = callback
                    false
                }
            }
            if (delivered) callback()
        }

        /** Called when the worker is about to read the image of a drawable, after which no capture joins it. */
        internal fun begin() {
            synchronized(lock) { leaveJoinable() }
        }

        /** A new useful consumer must start its own request once this one is selected for cancellation. */
        internal fun stopJoiningIfObsolete(): Boolean = synchronized(lock) {
            if (isCompleted) return@synchronized true
            @Suppress("UnsafeThirdPartyFunctionCall") // Private list under its lock; consumer queries are SDK-owned.
            val obsolete = callbacks.all { it is ImageWorkConsumer && !it.isImageWorkUseful() }
            if (obsolete) leaveJoinable()
            obsolete
        }

        override fun onSuccess(resourceId: String) {
            complete { callback -> callback.onSuccess(resourceId) }
        }

        override fun onFailure() {
            complete { callback -> callback.onFailure() }
        }

        override fun onDeferred() {
            complete { callback -> callback.defer() }
        }

        // Called with the owner lock held. Content keys include dimensions/config, so joined source sizes match.
        internal fun join(callback: ResourceResolverCallback) {
            callbacks.add(callback)
            if (key is CaptureKey.OfBitmapContent) {
                joinedBytes += reservedBytes
                pendingBytes += reservedBytes
            }
        }

        // Callbacks run after the lock is released, so their work never blocks captures starting on the main thread.
        private fun complete(result: (ResourceResolverCallback) -> Unit) {
            val waiting = synchronized(lock) {
                if (isCompleted) return
                isCompleted = true
                pendingBytes -= reservedBytes
                pendingCallbacks -= callbacks.size
                if (key.holdsDrawableStrongly) heldDrawables--
                reservations.forEach { reservation -> release(reservation) }
                leaveJoinable()
                callbacks.toMutableList().also { callbacks.clear() }
            }
            try {
                waiting.forEach { callback -> deliver { result(callback) } }
            } finally {
                waiting.clear()
                val completion = synchronized(lock) {
                    pendingBytes -= joinedBytes
                    isDelivered = true
                    onCompletion.also { onCompletion = null }
                }
                completion?.invoke()
            }
        }

        // Once this request stopped being joinable another one with an equal key can have taken its place.
        private fun leaveJoinable() {
            if (joinable[key] === this) joinable.remove(key)
        }
    }

    /** The pixels of an application bitmap as they were when it was first reserved, and the requests holding it. */
    internal class BitmapReservation(val identityHash: Int, val bitmap: WeakReference<Bitmap>, val byteCount: Long) {
        var holderCount = 1
    }

    internal companion object {
        internal const val MAX_PENDING_BYTES = 64L * 1024 * 1024
        internal const val HEAP_FRACTION = 4
        internal const val MAX_HELD_DRAWABLES = 64
        internal const val MAX_PENDING_CALLBACKS = 1024
        internal const val CAPTURE_CALLBACK_FAILED = "A Session Replay image capture callback threw an exception"
    }
}
