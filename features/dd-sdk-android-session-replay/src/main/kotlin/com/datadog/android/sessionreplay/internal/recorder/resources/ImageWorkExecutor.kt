/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/** Counts copying, queued and running work together, across every resolver sharing the image executor. */
internal class ImageWorkExecutor(private val delegate: ExecutorService) : AbstractExecutorService() {
    private val lock = Any()
    private val reservations = mutableSetOf<Reservation>()
    private val waiting = mutableMapOf<Owner, () -> Unit>()
    private var closed = false
    private var completed = 0L

    val completionVersion: Long get() = synchronized(lock) { completed }

    fun owner(): Owner = Owner()

    override fun execute(command: Runnable) {
        @Suppress("ThrowingInternalException", "UnsafeThirdPartyFunctionCall") // ExecutorService rejection contract.
        val reservation = owner().reserve() ?: throw RejectedExecutionException("Image work capacity unavailable")
        reservation.execute({ command.run() }, {})
    }

    override fun shutdown() {
        synchronized(lock) { closed = true; waiting.clear() }
        delegate.shutdown()
    }

    override fun shutdownNow(): List<Runnable> {
        val queued = synchronized(lock) {
            closed = true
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

        fun close() {
            synchronized(lock) {
                active = false
                @Suppress("UnsafeThirdPartyFunctionCall") // Private mutable map; owner keys use identity equality.
                waiting.remove(this)
            }
        }

        fun reserve(): Reservation? = synchronized(lock) {
            if (!active || isShutdown || reservations.size >= MAX_IMAGE_WORK) {
                null
            } else {
                Reservation().also {
                    @Suppress("UnsafeThirdPartyFunctionCall") // Private mutable identity set.
                    reservations.add(it)
                }
            }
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

    internal inner class Reservation {
        internal var state = State.RESERVED
        private var cancelled: (() -> Unit)? = null

        fun execute(action: () -> Unit, onCancelled: () -> Unit) {
            val admitted = synchronized(lock) {
                if (state != State.RESERVED || closed || delegate.isShutdown) {
                    false
                } else {
                    state = State.QUEUED
                    cancelled = onCancelled
                    true
                }
            }
            if (!admitted) {
                try { onCancelled() } finally { release() }
                @Suppress("ThrowingInternalException", "UnsafeThirdPartyFunctionCall") // Caught by the resolver.
                throw RejectedExecutionException("Image executor is closed")
            }
            try {
                // The plain image executor uses AbortPolicy; the resolver handles rejection.
                @Suppress("UnsafeThirdPartyFunctionCall")
                delegate.execute {
                    val run = synchronized(lock) {
                        if (state != State.QUEUED) {
                            false
                        } else {
                            state = State.RUNNING
                            cancelled = null
                            true
                        }
                    }
                    if (run) try { action() } finally { release() }
                }
            } catch (e: RejectedExecutionException) {
                cancel()
                @Suppress("ThrowingInternalException") // Propagate rejection to the resolver after releasing its slot.
                throw e
            }
        }

        fun release() {
            val callbacks = synchronized(lock) {
                if (state == State.DONE) return
                state = State.DONE
                cancelled = null
                @Suppress("UnsafeThirdPartyFunctionCall") // Private mutable set with identity keys.
                reservations.remove(this)
                completed++
                waiting.values.toList().also { waiting.clear() }
            }
            callbacks.forEach { it() }
        }

        internal fun cancel() {
            val callback = synchronized(lock) {
                if (state != State.QUEUED) return
                cancelled.also { cancelled = null; state = State.CANCELLING }
            }
            try { callback?.invoke() } finally { release() }
        }
    }

    internal enum class State { RESERVED, QUEUED, RUNNING, CANCELLING, DONE }

    internal companion object {
        internal const val MAX_IMAGE_WORK = 64
    }
}
