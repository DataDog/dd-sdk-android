/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.api.feature

import androidx.annotation.AnyThread
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.datastore.DataStoreHandler
import com.datadog.android.lint.InternalApi

/**
 * Represents a Datadog feature.
 */
interface FeatureScope {

    /**
     * Property to enable interaction with the data store.
     */
    val dataStore: DataStoreHandler

    /**
     * Utility to write an event, asynchronously.
     * @param withFeatureContexts Feature contexts ([DatadogContext.featuresContext] property) to include
     * in the [DatadogContext] provided. The value should be the feature names as declared by [Feature.name].
     * Default is empty, meaning that no feature contexts will be included.
     * @param callback an operation called with an up-to-date [DatadogContext]
     * and an [EventWriteScope]. Callback will be executed on a single context processing worker thread. Execution of
     * [EventWriteScope] will be done on a worker thread from I/O pool.
     * [DatadogContext] will have a state created at the moment this method is called.
     */
    @AnyThread
    fun withWriteContext(
        withFeatureContexts: Set<String> = emptySet(),
        callback: (datadogContext: DatadogContext, write: EventWriteScope) -> Unit
    )

    /**
     * Utility to read current [DatadogContext], asynchronously.
     * @param withFeatureContexts Feature contexts ([DatadogContext.featuresContext] property) to include
     * in the [DatadogContext] provided. The value should be the feature names as declared by [Feature.name].
     * Default is empty, meaning that no feature contexts will be included.
     * @param callback an operation called with an up-to-date [DatadogContext].
     * [DatadogContext] will have a state created at the moment this method is called.
     */
    @AnyThread
    fun withContext(
        withFeatureContexts: Set<String> = emptySet(),
        callback: (datadogContext: DatadogContext) -> Unit
    )

    /**
     * Same as [withWriteContext], but blocks the calling thread until [callback] has returned.
     *
     * The callback still runs on the context processing worker thread, so the calling thread must not
     * hold any lock that [callback] may need, otherwise the two will deadlock.
     *
     * @param withFeatureContexts Feature contexts ([DatadogContext.featuresContext] property) to include
     * in the [DatadogContext] provided. The value should be the feature names as declared by [Feature.name].
     * Default is empty, meaning that no feature contexts will be included.
     * @param callback an operation called with an up-to-date [DatadogContext]
     * and an [EventWriteScope]. Callback will be executed on a single context processing worker thread. Execution of
     * [EventWriteScope] will be done on a worker thread from I/O pool.
     * [DatadogContext] is a snapshot taken when [callback] starts executing, which is once every context
     * operation scheduled before this call has completed.
     * @return `true` if [callback] was executed, `false` if it could not be, for example because the
     * SDK core is not initialized or the operation could not be scheduled.
     *
     * **NOTE**: This API is for the internal use only and is not guaranteed to be stable.
     */
    @AnyThread
    @InternalApi
    fun withWriteContextSync(
        withFeatureContexts: Set<String> = emptySet(),
        callback: (datadogContext: DatadogContext, write: EventWriteScope) -> Unit
    ): Boolean

    /**
     * Send event to a given feature. It will be sent in a synchronous way.
     *
     * @param event Event to send.
     */
    fun sendEvent(event: Any)

    /**
     * Returns the original feature.
     */
    fun <T : Feature> unwrap(): T
}

/**
 * Scope for the event write operation which is invoked on the worker thread from I/O pool, which is different
 * from the context processing worker thread used for [FeatureScope.withWriteContext] callback invocation.
 */
typealias EventWriteScope = ((EventBatchWriter) -> Unit) -> Unit

/** Feature scope for SDK components that need to distinguish rejected submissions. */
interface FeatureScopeWithSubmissionResult : FeatureScope {
    /** Supplies the ordered context, or null when the context worker cannot run the operation. */
    @InternalApi
    @AnyThread
    fun withContextOrUnavailable(withWriter: Boolean, callback: (DatadogContext?, EventWriteSubmission?) -> Unit)
}

/** Handoff to the I/O worker for this context. */
fun interface EventWriteSubmission {
    /** Returns true when the I/O executor accepts the block. Disk persistence completes separately. */
    @InternalApi
    fun submit(block: (EventBatchWriter) -> Unit): Boolean
}
