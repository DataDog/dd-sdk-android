/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.trace.internal.net

import com.datadog.android.lint.InternalApi

/**
 * The context of a trace to be propagated through HTTP requests for Datadog tracing.
 */
@InternalApi
// TODO RUM-13441: this class should be internal after refactor of TracingInterceptor.
@Suppress("ForbiddenPublicDataClass")
data class TraceContext(
    /**
     * The trace id.
     */
    val traceId: String,
    /**
     * The span id.
     */
    val spanId: String,
    /**
     * The sampling priority.
     */
    val samplingPriority: Int
)
