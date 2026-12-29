/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.profiling.internal.utils

import android.content.Context
import android.os.Build
import android.os.ProfilingManager
import androidx.annotation.RequiresApi
import com.datadog.android.api.InternalLogger

internal const val LOG_PROFILING_MANAGER_UNAVAILABLE = "ProfilingManager system service is unavailable."

/**
 * Returns the [ProfilingManager] system service, or null if it is unavailable: some API 35+ devices
 * either lack the class (throwing [NoClassDefFoundError]) or don't register the service.
 * A user warning is logged when null is returned.
 */
@RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
internal fun Context.getProfilingManagerSafe(internalLogger: InternalLogger?): ProfilingManager? {
    var error: Throwable? = null
    val manager = try {
        getSystemService(ProfilingManager::class.java)
    } catch (e: LinkageError) {
        error = e
        null
    } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
        error = e
        null
    }
    if (manager == null) {
        internalLogger?.log(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            { LOG_PROFILING_MANAGER_UNAVAILABLE },
            error
        )
    }
    return manager
}
