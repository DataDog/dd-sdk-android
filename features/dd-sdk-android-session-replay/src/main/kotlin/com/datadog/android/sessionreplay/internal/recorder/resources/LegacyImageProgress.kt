/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

/**
 * Finishes one image pass while a legacy screen stays quiet. External draw/capture signals replace the retry scope,
 * invalidating the pass, including paths and mapper-created rasters that have no reusable resolver key.
 * Deadlines and clock readings use elapsed time since boot, in nanoseconds.
 * Only IDs survive between attempts; privacy guards run before a helper asks for a callback. Refused image
 * arguments and callbacks are never queued here. Remembered IDs are pruned to the current snapshot.
 */
internal class LegacyImageProgress(private val resolver: ResourceResolver) {
    private val lock = Any()
    private var pass: Pass? = null
    private var batch: Batch? = null

    fun begin(scope: Any, deadlineNs: Long, nowNs: () -> Long, recapture: () -> Unit) {
        resolver.resumeImageWork()
        synchronized(lock) {
            val active = pass?.takeIf { it.scope === scope } ?: Pass(scope, recapture).also {
                pass?.clear()
                pass = it
            }
            active.recapturePending = false
            batch = Batch(active, deadlineNs, nowNs)
        }
    }

    fun finish() {
        val waiting = synchronized(lock) {
            val current = batch ?: return
            batch = null
            current.pass.visibleIds = current.seen
            current.pass.states.keys.retainAll(current.seen)
            current
        }
        if (waiting.deferred) {
            resolver.whenImageWorkCompletes(waiting.observedVersion) { notify(waiting.pass) }
        }
    }

    fun stop() {
        resolver.stopImageWork()
        synchronized(lock) {
            pass?.stopped = true
            pass?.clear()
            pass = null
            batch = null
        }
    }

    /** A null result has delivered the cached result or placeholder synchronously. */
    fun callback(wireId: Long, receiver: ResourceResolverCallback): ResourceResolverCallback? {
        val current = synchronized(lock) {
            batch?.also {
                @Suppress("UnsafeThirdPartyFunctionCall") // Private mutable set of Long IDs.
                it.seen.add(wireId)
            }
        } ?: return receiver
        // Select state after reading the completion version, so a completion racing this selection wakes a retry.
        val version = resolver.imageWorkCompletionVersion
        val state = synchronized(lock) { current.pass.states[wireId] }
        return when (state) {
            is State.Pending -> {
                synchronized(lock) { current.defer(version) }
                receiver.onFailure()
                null
            }
            State.Failed -> {
                receiver.onFailure()
                null
            }
            is State.Resolved -> if (resolver.isResourceIdCurrent(state.resourceId)) {
                receiver.onSuccess(state.resourceId)
                null
            } else {
                startRequest(current, wireId, version, receiver)
            }
            null -> startRequest(current, wireId, version, receiver)
        }
    }

    private fun startRequest(
        current: Batch,
        wireId: Long,
        version: Long,
        receiver: ResourceResolverCallback
    ): ResourceResolverCallback {
        val pending = State.Pending()
        synchronized(lock) { current.pass.states[wireId] = pending }
        return Request(current, wireId, version, receiver, pending)
    }

    private inner class Request(
        private val current: Batch,
        private val wireId: Long,
        private val version: Long,
        private val receiver: ResourceResolverCallback,
        private val pending: State.Pending
    ) : DeferredResourceResolverCallback, ImageWorkConsumer {
        private var completed = false

        override fun isImageWorkUseful(): Boolean {
            val onTime = current.nowNs() <= current.deadlineNs
            return synchronized(lock) {
                !current.pass.stopped && (
                    onTime || (
                        pass === current.pass && current.pass.states[wireId] === pending &&
                            (batch === current || wireId in current.pass.visibleIds)
                        )
                    )
            }
        }

        override fun onSuccess(resourceId: String) {
            if (!complete(resourceId, deferred = false)) return
            try { receiver.onSuccess(resourceId) } finally {
                val remembered = synchronized(lock) {
                    pass === current.pass &&
                        (current.pass.states[wireId] as? State.Resolved)?.resourceId == resourceId
                }
                if (current.nowNs() > current.deadlineNs && remembered) notify(current.pass)
            }
        }

        override fun onFailure() {
            if (complete(resourceId = null, deferred = false)) receiver.onFailure()
        }

        override fun onDeferred() {
            if (complete(resourceId = null, deferred = true)) receiver.onFailure()
        }

        private fun complete(resourceId: String?, deferred: Boolean): Boolean = synchronized(lock) {
            if (completed) return@synchronized false
            completed = true
            if (pass === current.pass && current.pass.states[wireId] === pending) {
                when {
                    deferred -> {
                        current.pass.states.remove(wireId)
                        current.defer(version)
                    }
                    resourceId != null -> current.pass.states[wireId] = State.Resolved(resourceId)
                    else -> current.pass.states[wireId] = State.Failed
                }
            }
            true
        }
    }

    private fun notify(owner: Pass) {
        val callback = synchronized(lock) {
            if (pass !== owner || owner.recapturePending) return
            owner.recapturePending = true
            owner.recapture
        }
        callback?.invoke()
    }

    private sealed interface State {
        class Pending : State
        object Failed : State
        class Resolved(val resourceId: String) : State
    }

    private class Pass(val scope: Any, var recapture: (() -> Unit)?) {
        val states = mutableMapOf<Long, State>()
        var visibleIds: Set<Long> = emptySet()
        var recapturePending = false
        var stopped = false

        fun clear() {
            states.clear()
            visibleIds = emptySet()
            recapture = null
        }
    }

    private class Batch(val pass: Pass, val deadlineNs: Long, val nowNs: () -> Long) {
        val seen = mutableSetOf<Long>()
        var deferred = false
        var observedVersion = 0L

        fun defer(version: Long) {
            if (!deferred) {
                deferred = true
                observedVersion = version
            }
        }
    }
}
