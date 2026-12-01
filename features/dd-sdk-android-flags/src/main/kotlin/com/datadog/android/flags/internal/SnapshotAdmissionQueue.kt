/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.EventWriteSubmission
import com.datadog.android.api.feature.FeatureScopeWithSubmissionResult
import com.datadog.android.flags._FlagsInternalProxy.SnapshotExposureDecision
import com.datadog.android.privacy.TrackingConsent
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

private typealias Admission = (DatadogContext?, EventWriteSubmission?) -> Unit

internal class SnapshotAdmissionQueue(createTimer: () -> ScheduledExecutorService) {
    // Queued scope callbacks keep just a ticket. Timeout or stop releases the bridge completion and assignment.
    private inner class Ticket : Runnable {
        var deadline: ScheduledFuture<*>? = null

        override fun run() {
            claim()?.invoke(null, null)
        }

        fun finish(context: DatadogContext?, writer: EventWriteSubmission?) {
            val action = claim() ?: return
            deadline?.cancel(false)
            action(context, writer)
        }

        @Suppress("UnsafeThirdPartyFunctionCall") // The private map uses identity keys under its lock.
        private fun claim(): Admission? = synchronized(pending) { pending.remove(this) }
    }

    private val pending = mutableMapOf<Ticket, Admission>()
    private val timer = lazy {
        createTimer().also {
            if (it is ScheduledThreadPoolExecutor) {
                it.removeOnCancelPolicy = true
                it.executeExistingDelayedTasksAfterShutdownPolicy = false
            }
        }
    }
    private var closed = false

    fun submit(
        flagsFeatureScope: FeatureScopeWithSubmissionResult,
        send: Boolean,
        onDecision: (SnapshotExposureDecision) -> Unit,
        record: (EventWriteSubmission?) -> SnapshotExposureDecision
    ) {
        val ticket = register { context, writer ->
            val decision = if (context?.trackingConsent == TrackingConsent.GRANTED && (!send || writer != null)) {
                record(writer)
            } else {
                SnapshotExposureDecision.UNAVAILABLE
            }
            onDecision(decision)
        }
        if (ticket == null) {
            onDecision(SnapshotExposureDecision.UNAVAILABLE)
            return
        }
        flagsFeatureScope.withContextOrUnavailable(send, ticket::finish)
    }

    private fun register(action: Admission): Ticket? = synchronized(pending) {
        if (closed || pending.size >= MAX_PENDING) return null
        val ticket = Ticket()
        try {
            val executor = timer.value
            if (executor.isShutdown) return null
            @Suppress("UnsafeThirdPartyFunctionCall") // Positive deadline; rejected submissions fail closed.
            ticket.deadline = executor.schedule(ticket, TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (_: RejectedExecutionException) {
            return null
        }
        pending[ticket] = action
        ticket
    }

    fun close() {
        val canceled = synchronized(pending) {
            closed = true
            val actions = pending.values.toList()
            pending.keys.forEach { it.deadline?.cancel(false) }
            pending.clear()
            @Suppress("UnsafeThirdPartyFunctionCall") // The feature owns this executor and its delayed tasks.
            if (timer.isInitialized()) timer.value.shutdown()
            actions
        }
        canceled.forEach { it(null, null) }
    }

    internal companion object {
        const val MAX_PENDING = 256
        const val TIMEOUT_SECONDS = 5L
    }
}
