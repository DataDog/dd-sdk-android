/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.profiling.internal.perfetto

import android.os.ProfilingManager
import com.datadog.android.profiling.internal.ProfilingStartReason

/**
 * Type of trace captured in the profile. A single profile can contain several
 * trace types (e.g. system trace + stack sampling), hence the list on [PerfettoResult].
 */
internal enum class ProfileType(val value: String) {
    STACK_SAMPLING("stack_sampling"),
    SYSTEM_TRACE("system_trace"),
    HEAP_HISTOGRAM("heap_histogram"),
    HEAP_PROFILE("heap_profile")
}

/**
 * Result of a profiling request made through [ProfilingManager.requestProfiling].
 *
 * @param start the start time of the profiling in milliseconds since epoch.
 * @param startReason the start reason used to start profiler.
 * @param end the end time of the profiling in milliseconds since epoch.
 * @param resultFilePath the path to the file containing the profiling result.
 * @param profileTypes the types of traces contained in the profiling result.
 * @param bootNtpOffsetNs the offset between NTP-corrected time and the boot clock (NTP time - boot
 * time), in nanoseconds, as measured at capture time.
 */
internal data class PerfettoResult(
    val start: Long,
    val startReason: ProfilingStartReason,
    val end: Long,
    val resultFilePath: String,
    val profileTypes: List<ProfileType>,
    val bootNtpOffsetNs: Long
)
