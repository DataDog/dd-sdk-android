/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.storage

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.feature.RejectionAwareCallback
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.internal.rum.rumContext
import com.datadog.android.sessionreplay.internal.processor.EnrichedResource
import com.datadog.android.sessionreplay.internal.processor.asBinaryMetadata
import com.datadog.android.sessionreplay.internal.recorder.resources.ImageWorkExecutor

internal class SessionReplayResourcesWriter(
    private val sdkCore: FeatureSdkCore,
    private val imageWorkExecutor: ImageWorkExecutor = ImageWorkExecutor.DEFAULT
) : ResourcesWriter {
    private val owner = imageWorkExecutor.owner()
    private val lock = Any()
    private val pending = mutableMapOf<String, PendingWrite>()
    private var stopped = false
    private var draining = false
    private var drainRequested = false
    private val onCapacity: () -> Unit = { drainBuffered() }

    private val DatadogContext.rumApplicationId: String
        get() = featuresContext[Feature.RUM_FEATURE_NAME]?.rumContext()?.applicationId.orEmpty()

    override fun write(enrichedResource: EnrichedResource) = write(enrichedResource) {}

    override fun write(enrichedResource: EnrichedResource, onResult: (Boolean) -> Unit) {
        if (!enqueue(enrichedResource, onResult, fromImage = false)) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.MAINTAINER,
                { "Session Replay resource backlog is full; dropping resource" },
                onlyOnce = true
            )
            onResult(false)
        }
        drainBuffered()
    }

    override fun writeImage(enrichedResource: EnrichedResource, onResult: (Boolean) -> Unit) {
        // Image callers retain their existing admission slot until this callback finishes.
        if (!enqueue(enrichedResource, onResult, fromImage = true)) onResult(false)
    }

    fun stop() {
        @Suppress("UnsafeThirdPartyFunctionCall") // Private values under the writer lock, non-throwing predicate.
        val queued = synchronized(lock) {
            stopped = true
            pending.values.filter { !it.writing }
        }
        owner.close()
        queued.forEach { it.complete(false) }
    }

    private fun enqueue(
        resource: EnrichedResource,
        onResult: (Boolean) -> Unit,
        fromImage: Boolean
    ): Boolean {
        val action = synchronized(lock) {
            val existing = pending[resource.filename]
            when {
                isClosedFor(fromImage) || resource.resource.size > imageWorkExecutor.maxResourceBytes -> {
                    { Completion(onResult, reservation = null).deliver(false) }
                }
                existing != null -> existing.join(onResult, fromImage)
                else -> {
                    val bytes = if (fromImage) {
                        imageWorkExecutor.reserveEncodedResource(resource.resource.size, fromImage = true)
                    } else {
                        owner.reserveEncodedResource(resource.resource.size)
                            ?: owner.reserveBufferedResource(resource.resource.size)
                    }
                    if (bytes == null) {
                        null
                    } else {
                        val write = PendingWrite(
                            resource,
                            Completion(onResult, reservation = null),
                            bytes,
                            fromImage || bytes.tryStart(owner)
                        )
                        pending[resource.filename] = write
                        val dispatch = write.dispatched
                        val start: () -> Unit = { if (dispatch) write.start() }
                        start
                    }
                }
            }
        } ?: return false
        action()
        return true
    }

    private fun drainBuffered() {
        synchronized(lock) {
            if (draining) {
                drainRequested = true
                return
            }
            draining = true
        }
        var ownsDrain = true
        try {
            while (true) {
                synchronized(lock) { drainRequested = false }
                while (drainNext()) { /* Start only while admission makes progress. */ }
                val repeat = synchronized(lock) {
                    if (drainRequested) {
                        true
                    } else {
                        draining = false
                        ownsDrain = false
                        false
                    }
                }
                if (!repeat) return
            }
        } finally {
            if (ownsDrain) synchronized(lock) { draining = false }
        }
    }

    private fun drainNext(): Boolean {
        val version = imageWorkExecutor.completionVersion
        val next = synchronized(lock) { pending.values.firstOrNull { !it.dispatched } } ?: return false
        return if (imageWorkExecutor.isShutdown) {
            next.complete(false)
            true
        } else {
            val start = synchronized(lock) {
                if (stopped || next.result != null || next.dispatched) {
                    false
                } else {
                    next.bytes.tryStart(owner).also { if (it) next.dispatched = true }
                }
            }
            if (start) next.start() else owner.awaitResourceCompletion(version, onCapacity)
            start
        }
    }

    private fun isClosedFor(fromImage: Boolean): Boolean = stopped || (!fromImage && imageWorkExecutor.isShutdown)

    private inner class PendingWrite(
        resource: EnrichedResource,
        completion: Completion,
        val bytes: ImageWorkExecutor.EncodedReservation,
        var dispatched: Boolean
    ) {
        private val identifier = resource.filename
        private var resource: EnrichedResource? = resource
        val completions = mutableListOf(completion)
        var writing = false
        var result: Boolean? = null
            private set

        /** Called under the writer lock; the returned action runs after unlocking. */
        fun join(onResult: (Boolean) -> Unit, fromImage: Boolean): (() -> Unit)? {
            val completion = Completion(onResult, reservation = null)
            return when {
                result != null -> {
                    val success = result == true
                    val deliver: () -> Unit = { completion.deliver(success) }
                    deliver
                }
                !dispatched && fromImage -> {
                    bytes.startFromImage()
                    dispatched = true
                    addCompletion(completion)
                    val dispatch: () -> Unit = { start() }
                    dispatch
                }
                !dispatched -> {
                    // Followers must not occupy jobs while their leader still needs one.
                    { completion.deliver(false) }
                }
                else -> {
                    val reservation = if (fromImage) null else owner.reserve() ?: return null
                    addCompletion(Completion(onResult, reservation))
                    val joined: () -> Unit = {}
                    joined
                }
            }
        }

        fun start() {
            val feature = sdkCore.getFeature(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME)
            if (feature == null) {
                complete(false)
                return
            }
            feature.withWriteContext(
                setOf(Feature.RUM_FEATURE_NAME),
                object : (DatadogContext, EventWriteScope) -> Unit, RejectionAwareCallback {
                    override fun invoke(context: DatadogContext, write: EventWriteScope) {
                        if (synchronized(lock) { result != null }) return
                        write(object : (EventBatchWriter) -> Unit, RejectionAwareCallback {
                            override fun invoke(writer: EventBatchWriter) {
                                val value = synchronized(lock) {
                                    if (result != null) {
                                        null
                                    } else {
                                        resource.also {
                                            resource = null
                                            writing = true
                                        }
                                    }
                                } ?: return
                                var success = false
                                try {
                                    success = synchronized(this@SessionReplayResourcesWriter) {
                                        @Suppress("ThreadSafety") // EventWriteScope runs on I/O.
                                        writer.write(
                                            RawBatchEvent(
                                                value.resource,
                                                value.asBinaryMetadata(context.rumApplicationId)
                                            ),
                                            batchMetadata = null,
                                            eventType = EventType.DEFAULT
                                        )
                                    }
                                } finally {
                                    complete(success)
                                }
                            }

                            override fun onRejected() { complete(false) }
                        })
                    }

                    override fun onRejected() { complete(false) }
                }
            )
        }

        fun complete(success: Boolean) {
            val waiting = synchronized(lock) {
                if (result != null) return
                result = success
                resource = null
                if (!success && pending[identifier] === this) pending.remove(identifier)
                completions.toList().also { completions.clear() }
            }
            try {
                waiting.forEach { it.deliver(success) }
            } finally {
                // Successful callbacks publish hash membership before a new write can miss this entry.
                synchronized(lock) { if (pending[identifier] === this) pending.remove(identifier) }
                bytes.release()
            }
        }
        private fun addCompletion(completion: Completion) {
            @Suppress("UnsafeThirdPartyFunctionCall") // Private mutable list under the writer lock.
            completions.add(completion)
        }
    }

    private inner class Completion(
        private val callback: (Boolean) -> Unit,
        private val reservation: ImageWorkExecutor.Reservation?
    ) {
        @Suppress("TooGenericExceptionCaught") // Completion can reach mapper-provided job callbacks.
        fun deliver(success: Boolean) {
            try {
                callback(success)
            } catch (e: Exception) {
                logCallbackFailure(e)
            } catch (e: LinkageError) {
                logCallbackFailure(e)
            } catch (e: AssertionError) {
                logCallbackFailure(e)
            } finally {
                reservation?.release()
            }
        }
    }

    private fun logCallbackFailure(error: Throwable) {
        sdkCore.internalLogger.log(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            { "A Session Replay resource write callback threw an exception" },
            error,
            onlyOnce = true
        )
    }
}
