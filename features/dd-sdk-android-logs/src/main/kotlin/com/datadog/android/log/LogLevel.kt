/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.log

import android.util.Log

/**
 * Log levels ordered from least to most severe.
 *
 * Notice is more severe than Info and less severe than Warn. When forwarding to Logcat,
 * Notice uses Info priority and Emergency uses Assert priority.
 */
enum class LogLevel {
    /** Fine-grained diagnostic information, corresponding to Android Verbose. */
    TRACE,

    /** Diagnostic information useful when debugging. */
    DEBUG,

    /** Informational messages about normal operation. */
    INFO,

    /** Significant events during normal operation. */
    NOTICE,

    /** Potential problems that do not prevent operation. */
    WARN,

    /** Errors that prevent an operation from completing. */
    ERROR,

    /** Critical errors that require attention. */
    CRITICAL,

    /** Failures that make the application unusable. */
    EMERGENCY;

    companion object {
        /**
         * Converts an Android Log priority to a Datadog log level.
         *
         * Verbose maps to [TRACE] and Assert maps to [CRITICAL]. Unrecognized priorities
         * map to [DEBUG]. Android has no Notice or Emergency priority.
         *
         * @param priority an Android Log.* constant
         */
        @JvmStatic
        fun fromAndroidPriority(priority: Int): LogLevel {
            return when (priority) {
                Log.VERBOSE -> TRACE
                Log.DEBUG -> DEBUG
                Log.INFO -> INFO
                Log.WARN -> WARN
                Log.ERROR -> ERROR
                Log.ASSERT -> CRITICAL
                else -> DEBUG
            }
        }
    }
}
