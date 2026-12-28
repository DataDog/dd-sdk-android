/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.integration

import com.datadog.android.sessionreplay.internal.composition.CancellableCaptureWork
import com.datadog.android.sessionreplay.internal.composition.CaptureTaskScheduler
import com.datadog.android.sessionreplay.internal.composition.CaptureTimeProvider
import java.util.PriorityQueue
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

internal class ReplayTestScheduler : CaptureTaskScheduler, CaptureTimeProvider {
    private data class Task(
        val dueNs: Long,
        val sequence: Long,
        val action: () -> Unit,
        val owner: Any? = null,
        var cancelled: Boolean = false
    )
    private val tasks = PriorityQueue(compareBy<Task> { it.dueNs }.thenBy { it.sequence })
    private var sequence = 0L
    var executed = 0
        private set
    var nowNs = 0L
        private set
    val pending: Int get() = tasks.size

    override fun elapsedRealtimeNanos(): Long = nowNs

    override fun schedule(delayNs: Long, task: () -> Unit): CancellableCaptureWork = enqueue(delayNs, action = task)

    fun enqueue(delayNs: Long, owner: Any? = null, action: () -> Unit): CancellableCaptureWork {
        val item = Task(nowNs + delayNs, sequence++, action, owner)
        tasks += item
        return CancellableCaptureWork { item.cancelled = true }
    }

    fun cancel(owner: Any) { tasks.filter { it.owner === owner }.forEach { it.cancelled = true } }

    fun elapse(durationNs: Long) { nowNs += durationNs }

    fun drain() {
        var steps = 0
        while (tasks.isNotEmpty()) {
            check(++steps < 30_000) { "SDK did not quiesce; pending=${tasks.size}" }
            val next = tasks.remove()
            nowNs = maxOf(nowNs, next.dueNs)
            if (!next.cancelled) {
                executed++
                next.action()
            }
        }
    }
}

internal class ReplayImageWorker(
    private val loop: ReplayTestScheduler,
    private val initialStallNs: Long,
    private val stepNs: Long = WORKER_STEP_NS
) : AbstractExecutorService() {
    private var nextAvailableNs: Long? = null
    private var stopped = false
    var pending = 0
        private set
    var peakPending = 0
        private set
    var submitted = 0
        private set
    var rejectNext = false

    override fun execute(command: Runnable) {
        if (rejectNext || stopped) {
            rejectNext = false
            throw RejectedExecutionException("Test executor rejected submission")
        }
        pending++
        submitted++
        peakPending = maxOf(peakPending, pending)
        val endNs = maxOf(loop.nowNs, nextAvailableNs ?: (loop.nowNs + initialStallNs)) + stepNs
        nextAvailableNs = endNs
        loop.schedule(endNs - loop.nowNs) {
            pending--
            command.run()
        }
    }

    override fun shutdown() { stopped = true }
    override fun shutdownNow(): List<Runnable> {
        shutdown()
        return emptyList()
    }
    override fun isShutdown(): Boolean = stopped
    override fun isTerminated(): Boolean = stopped && pending == 0
    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = isTerminated
}

private const val WORKER_STEP_NS = 1_000_000L
