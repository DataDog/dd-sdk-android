/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.log.internal.utils

import android.util.Log
import com.datadog.android.log.LogLevel
import com.datadog.android.log.internal.domain.DatadogLogGenerator

internal fun Int.toLogLevel(): LogLevel {
    // Preserve the crash severity accepted by the legacy integer logging API.
    return if (this == DatadogLogGenerator.CRASH) LogLevel.EMERGENCY else LogLevel.fromAndroidPriority(this)
}

internal fun LogLevel.toAndroidPriority(): Int {
    return when (this) {
        LogLevel.TRACE -> Log.VERBOSE
        LogLevel.DEBUG -> Log.DEBUG
        LogLevel.INFO, LogLevel.NOTICE -> Log.INFO
        LogLevel.WARN -> Log.WARN
        LogLevel.ERROR -> Log.ERROR
        LogLevel.CRITICAL, LogLevel.EMERGENCY -> Log.ASSERT
    }
}
