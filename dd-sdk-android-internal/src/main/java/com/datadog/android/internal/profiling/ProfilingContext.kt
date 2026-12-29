/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.internal.profiling

import com.datadog.android.internal.FeatureContextKeys
import com.datadog.android.internal.profiling.quota.QuotaReason

/**
 * Snapshot of profiling state exchanged between SDK features.
 *
 * Public for access across SDK modules; it is an SDK-internal API.
 *
 * @property continuousSampleRate Sample rate (0..100) configured for continuous profiling.
 * @property applicationLaunchSampleRate Sample rate (0..100) configured for application launch profiling.
 * @property isAnrEnabled Whether ANR-triggered profiling is enabled.
 * @property isProfilerRunning Whether the profiler is currently running.
 * @property isOomTriggerRegistered Whether the OOM system trigger is currently registered.
 * @property quotaDeniedReason Reason the quota API denied profiling, or null when profiling is
 * allowed or no quota decision was made.
 * @property quotaDeniedSessionId RUM session id the [quotaDeniedReason] decision was made for, so
 * readers can ignore a decision that belongs to a previous session.
 */
data class ProfilingContext(
    val continuousSampleRate: Float = 0f,
    val applicationLaunchSampleRate: Float = 0f,
    val isAnrEnabled: Boolean = false,
    val isProfilerRunning: Boolean = false,
    val isOomTriggerRegistered: Boolean = false,
    val quotaDeniedReason: QuotaReason? = null,
    val quotaDeniedSessionId: String? = null
)

/** Returns the published profiling snapshot, or null if the entry is absent or has an unexpected type. */
fun Map<String, Any?>.profilingContext(): ProfilingContext? =
    this[FeatureContextKeys.PROFILING_CONTEXT] as? ProfilingContext
