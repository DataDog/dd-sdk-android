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
import com.datadog.android.rum.internal.domain.scope.toErrorQuotaReason
import com.datadog.android.rum.model.ErrorEvent

/**
 * Whether the profiler is currently running, as published by the profiling feature.
 */
internal fun DatadogContext.isProfilerRunning(): Boolean =
    profilingContext()?.isProfilerRunning == true

/**
 * Whether the OOM system trigger is registered, as published by the profiling feature.
 */
internal fun DatadogContext.isProfilingOomTriggerRegistered(): Boolean =
    profilingContext()?.isOomTriggerRegistered == true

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

/**
 * Resolves the profiling status for an OOM RUM error in [currentSessionId].
 *
 * Returns `null` when the OOM trigger is not registered. When registered, honors any known
 * quota denial for [currentSessionId] with [ErrorEvent.ProfilingStatus.STOPPED] and its
 * quota reason before falling back to [ErrorEvent.ProfilingStatus.RUNNING].
 */
internal fun DatadogContext.resolveOomErrorProfilingStatus(
    currentSessionId: String?
): ErrorEvent.Profiling? {
    if (!isProfilingOomTriggerRegistered()) return null
    val quotaReason = resolveProfilingQuotaReason(currentSessionId)
    return if (quotaReason != null) {
        ErrorEvent.Profiling(
            status = ErrorEvent.ProfilingStatus.STOPPED,
            quotaReason = quotaReason.toErrorQuotaReason()
        )
    } else {
        ErrorEvent.Profiling(status = ErrorEvent.ProfilingStatus.RUNNING)
    }
}

private fun DatadogContext.profilingContext(): ProfilingContext? =
    featuresContext[Feature.PROFILING_FEATURE_NAME]?.profilingContext()
