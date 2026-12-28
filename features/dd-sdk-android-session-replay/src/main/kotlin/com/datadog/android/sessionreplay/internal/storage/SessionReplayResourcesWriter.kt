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
import com.datadog.android.sessionreplay.internal.ResourcesFeature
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

    private val DatadogContext.rumApplicationId: String
        get() = featuresContext[Feature.RUM_FEATURE_NAME]?.rumContext()?.applicationId.orEmpty()

    override fun write(enrichedResource: EnrichedResource) = write(enrichedResource) {}

    override fun write(enrichedResource: EnrichedResource, onResult: (Boolean) -> Unit) {
        val reservation = owner.reserve()
        if (reservation == null) {
            onResult(false)
        } else {
            enqueue(enrichedResource, Completion(onResult, reservation), fromImage = false)
        }
    }

    override fun writeImage(enrichedResource: EnrichedResource, onResult: (Boolean) -> Unit) {
        // Image callers retain their existing admission slot until this callback finishes.
        enqueue(enrichedResource, Completion(onResult, reservation = null), fromImage = true)
    }

    fun stop() {
        owner.close()
        @Suppress("UnsafeThirdPartyFunctionCall") // Private values under the writer lock, non-throwing predicate.
        val queued = synchronized(lock) {
            stopped = true
            pending.values.filter { !it.writing }
        }
        queued.forEach { it.complete(false) }
    }

    private fun enqueue(resource: EnrichedResource, completion: Completion, fromImage: Boolean) {
        var immediateResult: Boolean? = null
        val write = synchronized(lock) {
            when {
                stopped || resource.resource.size > ResourcesFeature.STORAGE_CONFIGURATION.maxItemSize -> {
                    immediateResult = false
                    null
                }
                pending[resource.filename] != null -> {
                    val existing = pending[resource.filename]
                    if (existing?.result != null) {
                        immediateResult = existing.result
                    } else {
                        @Suppress("UnsafeThirdPartyFunctionCall") // Private mutable list under the writer lock.
                        existing?.completions?.add(completion)
                    }
                    null
                }
                else -> {
                    val bytes = imageWorkExecutor.reserveEncodedResource(resource.resource.size, fromImage)
                    if (bytes == null) {
                        immediateResult = false
                        null
                    } else {
                        PendingWrite(resource, completion, bytes).also { pending[resource.filename] = it }
                    }
                }
            }
        }
        immediateResult?.let { completion.deliver(it) }
        write?.start()
    }

    private inner class PendingWrite(
        resource: EnrichedResource,
        completion: Completion,
        private val bytes: ImageWorkExecutor.EncodedReservation
    ) {
        private val identifier = resource.filename
        private var resource: EnrichedResource? = resource
        val completions = mutableListOf(completion)
        var writing = false
        var result: Boolean? = null
            private set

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
                                    if (result != null) null else resource.also { resource = null; writing = true }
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
