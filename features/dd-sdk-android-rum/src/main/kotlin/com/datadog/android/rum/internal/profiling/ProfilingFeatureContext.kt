/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.profiling

import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.Feature
import com.datadog.android.internal.profiling.ProfilingContext
import com.datadog.android.internal.profiling.profilingContext
import com.datadog.android.internal.profiling.quota.QuotaReason

/**
 * Whether the profiler is currently running, as published by the profiling feature.
 */
internal fun DatadogContext.isProfilerRunning(): Boolean =
    profilingContext()?.isProfilerRunning == true

/**
 * Returns the profiling quota-denied reason only when it applies to [currentSessionId].
 *
 * The profiling feature stamps each quota decision with the session id it was made for. A reason
 * left over from a previous session — e.g. published before the current session's quota check has
 * resolved — has a mismatching session id and is treated as absent.
 */
internal fun DatadogContext.resolveProfilingQuotaReason(currentSessionId: String?): QuotaReason? {
    val profilingContext = profilingContext() ?: return null
    val quotaSessionId = profilingContext.quotaDeniedSessionId
    return profilingContext.quotaDeniedReason
        ?.takeIf { quotaSessionId != null && quotaSessionId == currentSessionId }
}

private fun DatadogContext.profilingContext(): ProfilingContext? =
    featuresContext[Feature.PROFILING_FEATURE_NAME]?.profilingContext()
