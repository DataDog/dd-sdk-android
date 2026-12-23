/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.diagnostics

import com.datadog.tools.annotation.NoOpImplementation

/**
 * Writes structured feature flags debug records.
 *
 * `Datadog.setVerbosity(Log.DEBUG)` enables the records. At a higher verbosity level, an event builds no record and
 * does not call its details function.
 */
@NoOpImplementation
internal interface FlagsDebugLogger {

    /**
     * Writes one record for the event [name].
     *
     * @param name the event name, for example `fetch.started`.
     * @param details builds the event fields. It runs only when debug records are enabled.
     */
    fun event(name: String, details: () -> Map<String, Any?>)

    /**
     * Returns a logger for [component] that shares the client, the provider instance ID and the sequence of this
     * logger.
     */
    fun child(component: String): FlagsDebugLogger
}

/** The debug event names. They match the browser SDK event names. */
internal object FlagsDebugEvent {
    const val DEBUG_ENABLED = "debug.enabled"
    const val INIT_FAILED = "init.failed"
    const val CONFIGURATION_SELECTION = "configuration.selection"
    const val CONTEXT_RECEIVED = "context.received"
    const val CONTEXT_INVALID = "context.invalid"
    const val FETCH_STARTED = "fetch.started"
    const val FETCH_COMPLETED = "fetch.completed"
    const val FETCH_FAILED = "fetch.failed"
    const val FETCH_TIMEOUT = "fetch.timeout"
    const val CONFIGURATION_DECODED = "configuration.decoded"
    const val CONFIGURATION_DECODE_FAILED = "configuration.decode_failed"
    const val CONFIGURATION_REJECTED = "configuration.rejected"
    const val CONFIGURATION_INSTALLED = "configuration.installed"
    const val CONFIGURATION_DISCARDED = "configuration.discarded"
    const val CACHE_READ_COMPLETED = "cache.read_completed"
    const val CACHE_READ_FAILED = "cache.read_failed"
    const val CACHE_WRITE_COMPLETED = "cache.write_completed"
    const val CACHE_WRITE_FAILED = "cache.write_failed"
    const val PROVIDER_STATE_CHANGED = "provider.state_changed"
    const val PROVIDER_LISTENER_FAILED = "provider.listener_failed"
    const val EVALUATION_COMPLETED = "evaluation.completed"
    const val EXPOSURE_DECISION = "exposure.decision"
    const val TRACKING_SKIPPED = "tracking.skipped"
    const val RUM_ANNOTATION = "rum.annotation"
    const val SHUTDOWN_COMPLETED = "shutdown.completed"

    const val COMPONENT_NETWORK = "network"
    const val COMPONENT_CONFIGURATION = "configuration"
    const val COMPONENT_CACHE = "cache"
    const val COMPONENT_PROVIDER = "provider"
    const val COMPONENT_EVALUATION = "evaluation"
}

/** The debug record field names that several events share. They match the browser SDK field names. */
internal object FlagsDebugField {
    const val ALLOCATION_KEY = "allocationKey"
    const val CACHE = "cache"
    const val CONTEXT = "context"
    const val ERROR = "error"
    const val FLAG_COUNT = "flagCount"
    const val FLAG_KEY = "flagKey"
    const val REASON = "reason"
    const val STATE = "state"
    const val VALUE = "value"
    const val VARIANT = "variant"
}
