/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.internal

/**
 * Keys used to share state across features via the features context.
 */
object FeatureContextKeys {
    /** Immutable [com.datadog.android.internal.rum.RumContext] snapshot published by RUM. */
    const val RUM_CONTEXT: String = "rum_context"

    /** Immutable [com.datadog.android.internal.profiling.ProfilingContext] snapshot published by profiling. */
    const val PROFILING_CONTEXT: String = "profiling_context"

    /**
     * Current RUM session identifier. Written by the RUM feature into its own feature
     * context on every session renewal; read by other features (e.g. profiling) that
     * subscribe via [com.datadog.android.api.feature.FeatureContextUpdateReceiver].
     */
    const val RUM_SESSION_ID: String = "session_id"

    /**
     * Sample rate (0..100) of the current RUM session. Written by the RUM feature into
     * its own feature context; read by other features that need to combine it with their
     * own sampling.
     */
    const val RUM_SESSION_SAMPLE_RATE: String = "session_sample_rate"

    /**
     * State of the current RUM session, as one of [RumSessionConstants.SESSION_STATE_*].
     * Written by the RUM feature into its own feature context; read by other features that
     * need to know whether the session is being tracked (i.e. sampled in) without
     * recomputing the sampling decision themselves.
     */
    const val RUM_SESSION_STATE: String = "session_state"
}
