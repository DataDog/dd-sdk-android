/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import com.datadog.android.api.InternalLogger

/**
 * Runs [block], which calls into application or Compose drawing code (draw lambdas, paragraph paint,
 * semantics actions), and returns null when that code throws an exception. Errors still propagate:
 * they signal a state the VM cannot recover from. Wrap only the external call: SDK allocations stay
 * outside so their failures still reach the decomposition boundary.
 */
@Suppress("TooGenericExceptionCaught") // Application callbacks can throw any exception.
internal inline fun <T : Any> InternalLogger.callApplication(
    noinline failureMessage: () -> String,
    block: () -> T?
): T? = try {
    block()
} catch (e: Exception) {
    log(InternalLogger.Level.WARN, InternalLogger.Target.TELEMETRY, failureMessage, e, onlyOnce = true)
    null
}
