/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.log.internal.logger

import com.datadog.android.log.LogLevel

internal class ConditionalLogHandler(
    internal val delegateHandler: LogHandler,
    internal val condition: (LogLevel, Throwable?) -> Boolean
) : LogHandler {
    override fun handleLog(
        level: LogLevel,
        message: String,
        throwable: Throwable?,
        attributes: Map<String, Any?>,
        tags: Set<String>,
        timestamp: Long?
    ) {
        @Suppress("UnsafeThirdPartyFunctionCall") // internal safe call
        if (condition(level, throwable)) {
            delegateHandler.handleLog(level, message, throwable, attributes, tags, timestamp)
        }
    }

    override fun handleLog(
        level: LogLevel,
        message: String,
        errorKind: String?,
        errorMessage: String?,
        errorStacktrace: String?,
        attributes: Map<String, Any?>,
        tags: Set<String>,
        timestamp: Long?
    ) {
        @Suppress("UnsafeThirdPartyFunctionCall") // internal safe call
        if (condition(level, null)) {
            delegateHandler.handleLog(
                level,
                message,
                errorKind,
                errorMessage,
                errorStacktrace,
                attributes,
                tags,
                timestamp
            )
        }
    }
}
