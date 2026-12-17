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

    /** Whether Session Replay has persisted records for a view, stored in that view's metadata. */
    const val SESSION_REPLAY_VIEW_HAS_REPLAY: String = "has_replay"

    /** Number of persisted Session Replay records for a view, stored as a [Long] in its metadata. */
    const val SESSION_REPLAY_VIEW_RECORDS_COUNT: String = "records_count"
}
