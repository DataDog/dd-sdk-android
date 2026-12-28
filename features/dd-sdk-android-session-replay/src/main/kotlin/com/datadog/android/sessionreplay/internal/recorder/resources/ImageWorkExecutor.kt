/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import com.datadog.android.sessionreplay.internal.ResourcesFeature
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Counts copying, queued and running work together, across every resolver sharing the image executor. */
internal class ImageWorkExecutor(
    private val delegate: ExecutorService,
    internal val maxEncodedBytes: Long = minOf(MAX_ENCODED_BYTES, Runtime.getRuntime().maxMemory() / HEAP_FRACTION),
    internal val maxResourceBytes: Long = ResourcesFeature.STORAGE_CONFIGURATION.maxItemSize
) : AbstractExecutorService() {
    private val lock = Any()
    private val reservations = mutableSetOf<Reservation>()
    private val waiting = mutableMapOf<Owner, () -> Unit>()
    private var lifecycle = Lifecycle.OPEN
    private val closed: Boolean get() = lifecycle != Lifecycle.OPEN
    private var completed = 0L
    private val parked = mutableListOf<Reservation>()
    private var encodedBytes = 0L
    private var encoding: Reservation? = null
    private var encodingHeadroom = 0L

    val completionVersion: Long get() = synchronized(lock) { completed }

    fun owner(): Owner = Owner()

    /** Encoding reserves the maximum accepted output before compression; custom resources reserve their actual size. */
    fun reserveEncodedResource(byteCount: Int, fromImage: Boolean): EncodedReservation? = synchronized(lock) {
        reserveEncodedResource(byteCount, fromImage, reservation = null)
    }

    @Suppress("ReturnCount") // Each failed budget guard leaves admission unchanged.
    private fun reserveEncodedResource(
        byteCount: Int,
        fromImage: Boolean,
        reservation: Reservation?
    ): EncodedReservation? {
        val size = byteCount.toLong()
        when {
            size > maxResourceBytes -> return null
            fromImage -> {
                if (encoding?.state != State.RUNNING || (size > encodingHeadroom && encodedBytes != 0L)) {
                    return null
                }
                encodingHeadroom = (encodingHeadroom - size).coerceAtLeast(0L)
            }
            encodedBytes + encodingHeadroom > 0L &&
                encodedBytes + encodingHeadroom + size > maxEncodedBytes -> return null
        }
        encodedBytes += size
        return EncodedReservation(size, reservation)
    }

    private fun claimEncoding(reservation: Reservation): Boolean {
        if (encoding === reservation) return true
        val headroom = minOf(maxEncodedBytes, maxResourceBytes)
        val admitted = encoding == null && (encodedBytes == 0L || encodedBytes + headroom <= maxEncodedBytes)
        if (admitted) {
            encoding = reservation
            encodingHeadroom = headroom
        }
        return admitted
    }

    @Suppress("ReturnCount") // Each exit leaves parked work for a later capacity release.
    private fun resumeEncoding() {
        val next = synchronized(lock) {
            if (lifecycle == Lifecycle.STOPPED || delegate.isShutdown || encoding != null) return
            val next = parked.firstOrNull { it.state == State.QUEUED } ?: return
            if (!claimEncoding(next)) return
            @Suppress("UnsafeThirdPartyFunctionCall") // Private mutable list under its lock; identity element.
            parked.remove(next)
            next
        }
        next.dispatch(propagateRejection = false)
    }

    private fun shutdownIfDrained() {
        @Suppress("UnsafeThirdPartyFunctionCall") // Private set under its lock with a non-throwing predicate.
        val drained = synchronized(lock) {
            if (lifecycle == Lifecycle.DRAINING && reservations.none { it.state == State.QUEUED }) {
                lifecycle = Lifecycle.STOPPED
                true
            } else {
                false
            }
        }
        if (drained) delegate.shutdown()
    }

    internal inner class EncodedReservation(
        private val bytes: Long,
        private val reservation: Reservation?
    ) {
        private var released = false

        fun release() {
            val callbacks = synchronized(lock) {
                if (released) return
                released = true
                encodedBytes -= bytes
                completed++
                waiting.values.toList().also { waiting.clear() }
            }
            reservation?.release()
            resumeEncoding()
            callbacks.forEach { it() }
        }
    }

    override fun execute(command: Runnable) {
        @Suppress("ThrowingInternalException", "UnsafeThirdPartyFunctionCall") // ExecutorService rejection contract.
        val reservation = owner().reserve() ?: throw RejectedExecutionException("Image work capacity unavailable")
        reservation.execute({ command.run() }, {})
    }

    override fun shutdown() {
        synchronized(lock) {
            if (lifecycle == Lifecycle.OPEN) lifecycle = Lifecycle.DRAINING
            waiting.clear()
        }
        shutdownIfDrained()
    }

    override fun shutdownNow(): List<Runnable> {
        val queued = synchronized(lock) {
            lifecycle = Lifecycle.STOPPED
            waiting.clear()
            reservations.filter { it.state == State.QUEUED }
        }
        val removed = delegate.shutdownNow()
        queued.forEach { it.cancel() }
        return removed
    }

    override fun isShutdown(): Boolean = synchronized(lock) { closed || delegate.isShutdown }
    override fun isTerminated(): Boolean = delegate.isTerminated

    @Suppress("UnsafeThirdPartyFunctionCall") // ExecutorService contract propagates interruption to its caller.
    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = delegate.awaitTermination(timeout, unit)

    /** A stopped resolver leaves no callback in the shared worker, even when other cores keep using it. */
    internal inner class Owner {
        private var active = true

        fun open() { synchronized(lock) { active = true } }

        fun hasCapacity(): Boolean = synchronized(lock) {
            active && !isShutdown && reservations.size < MAX_IMAGE_WORK && (
                encodedBytes == 0L || encodedBytes + minOf(maxEncodedBytes, maxResourceBytes) <= maxEncodedBytes
                )
        }

        fun close(cancelQueued: Boolean = false) {
            val queued = synchronized(lock) {
                active = false
                @Suppress("UnsafeThirdPartyFunctionCall") // Private mutable map; owner keys use identity equality.
                waiting.remove(this)
                if (cancelQueued) reservations.filter { it.owner === this && it.state == State.QUEUED } else emptyList()
            }
            queued.forEach { it.cancel() }
        }

        internal fun isOpen(): Boolean = synchronized(lock) { active }

        fun reserve(): Reservation? = synchronized(lock) {
            if (!active || isShutdown || reservations.size >= MAX_IMAGE_WORK) {
                null
            } else {
                Reservation(this).also {
                    @Suppress("UnsafeThirdPartyFunctionCall") // Private mutable identity set.
                    reservations.add(it)
                }
            }
        }

        /** Atomically admits custom payload bytes and their job, without publishing a transient release on refusal. */
        fun reserveEncodedResource(byteCount: Int): EncodedReservation? = synchronized(lock) {
            if (!active || isShutdown || reservations.size >= MAX_IMAGE_WORK) return@synchronized null
            val reservation = Reservation(this)
            val bytes = reserveEncodedResource(byteCount, fromImage = false, reservation) ?: return@synchronized null
            @Suppress("UnsafeThirdPartyFunctionCall") // Private mutable identity set.
            reservations.add(reservation)
            bytes
        }

        // The observed version closes the completion-before-registration race. A byte-budget refusal also waits
        // for completion, even if there is spare job capacity; repeatedly polling spare capacity would spin.
        fun awaitCompletion(observedVersion: Long, callback: () -> Unit) {
            val notify = synchronized(lock) {
                if (!active || closed || delegate.isShutdown) return
                if (completed != observedVersion) {
                    @Suppress("UnsafeThirdPartyFunctionCall") // Private mutable map with identity keys.
                    waiting.remove(this)
                    true
                } else {
                    waiting[this] = callback
                    false
                }
            }
            if (notify) callback()
        }
    }

    internal inner class Reservation(internal val owner: Owner) {
        internal var state = State.RESERVED
        private var cancelled: (() -> Unit)? = null
        private var actionFinished = false
        private var completionFinished = true
        private var action: (() -> Unit)? = null
        private var worker: Runnable? = null
        private var submissions = 0

        /** Keep the slot through downstream delivery, even when the image worker has returned. */
        fun awaitCompletion(register: (() -> Unit) -> Unit) {
            synchronized(lock) { completionFinished = false }
            register {
                val shouldRelease = synchronized(lock) { completionFinished = true; actionFinished }
                if (shouldRelease) release()
            }
        }

        fun execute(action: () -> Unit, onCancelled: () -> Unit) {
            val admitted = synchronized(lock) {
                if (state != State.RESERVED || isShutdown || !owner.isOpen()) {
                    false
                } else {
                    state = State.QUEUED
                    cancelled = onCancelled
                    this.action = action
                    worker = Runnable { runAction() }
                    true
                }
            }
            if (!admitted) {
                try { onCancelled() } finally { release() }
                @Suppress("ThrowingInternalException", "UnsafeThirdPartyFunctionCall") // Caught by the resolver.
                throw RejectedExecutionException("Image executor is closed")
            }
            dispatch(propagateRejection = true)
        }

        internal fun dispatch(propagateRejection: Boolean) {
            val task = synchronized(lock) {
                if (state != State.QUEUED) return
                submissions++
                worker
            } ?: return
            try {
                // The plain image executor uses AbortPolicy; the resolver handles rejection.
                @Suppress("UnsafeThirdPartyFunctionCall")
                delegate.execute(task)
            } catch (e: RejectedExecutionException) {
                cancel()
                @Suppress("ThrowingInternalException") // Propagate rejection to the resolver after releasing its slot.
                if (propagateRejection) throw e
            } finally {
                val finish = synchronized(lock) { submissions--; submissions == 0 && state == State.CANCELLING }
                if (finish) finishCancellation()
            }
        }

        private fun runAction() {
            val selected = synchronized(lock) {
                if (state != State.QUEUED) return
                if (!claimEncoding(this)) {
                    @Suppress("UnsafeThirdPartyFunctionCall") // Private mutable list under its lock.
                    parked.add(this)
                    return
                }
                state = State.RUNNING
                cancelled = null
                worker = null
                action.also { action = null }
            }
            try {
                selected?.invoke()
            } finally {
                val shouldRelease = synchronized(lock) {
                    encoding = null
                    encodingHeadroom = 0L
                    actionFinished = true
                    completionFinished
                }
                if (shouldRelease) release()
                resumeEncoding()
            }
        }

        fun release() {
            val callbacks = synchronized(lock) {
                if (state == State.DONE) return
                state = State.DONE
                cancelled = null
                action = null
                worker = null
                @Suppress("UnsafeThirdPartyFunctionCall") // Private mutable list under its lock; identity element.
                parked.remove(this)
                @Suppress("UnsafeThirdPartyFunctionCall") // Private mutable set with identity keys.
                reservations.remove(this)
                completed++
                waiting.values.toList().also { waiting.clear() }
            }
            callbacks.forEach { it() }
            shutdownIfDrained()
        }

        internal fun cancel() {
            val finish = synchronized(lock) {
                if (state != State.QUEUED) return
                state = State.CANCELLING
                if (encoding === this) { encoding = null; encodingHeadroom = 0L }
                submissions == 0
            }
            if (finish) finishCancellation()
        }

        private fun finishCancellation() {
            val (task, callback) = synchronized(lock) {
                worker.also { worker = null } to cancelled.also { cancelled = null }
            }
            // A concurrent execute may enqueue after cancellation. Retain admission until submission returns,
            // then unlink its wrapper before making the logical slot available to another owner.
            if (task != null) (delegate as? ThreadPoolExecutor)?.remove(task)
            try { callback?.invoke() } finally { release(); resumeEncoding() }
        }
    }

    internal enum class State { RESERVED, QUEUED, RUNNING, CANCELLING, DONE }
    private enum class Lifecycle { OPEN, DRAINING, STOPPED }

    internal companion object {
        internal const val MAX_IMAGE_WORK = 64
        private const val HEAP_FRACTION = 4
        private const val MAX_ENCODED_BYTES = 64L * 1024 * 1024
        private const val THREAD_POOL_MAX_KEEP_ALIVE_MS = 5000L

        // Shared across cores as before: admission also covers encoded bytes awaiting persistence.
        @Suppress("UnsafeThirdPartyFunctionCall") // Positive sizes and a non-null bounded queue.
        internal val DEFAULT = ImageWorkExecutor(
            ThreadPoolExecutor(
                1,
                1,
                THREAD_POOL_MAX_KEEP_ALIVE_MS,
                TimeUnit.MILLISECONDS,
                LinkedBlockingDeque(MAX_IMAGE_WORK)
            )
        )
    }
}
