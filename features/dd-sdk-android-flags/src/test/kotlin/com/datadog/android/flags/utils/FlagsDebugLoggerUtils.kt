/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.utils

import com.datadog.android.api.InternalLogger
import com.datadog.android.flags.internal.FlagsFeature
import com.datadog.android.flags.internal.diagnostics.FlagsDebugLogger
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

internal const val DEBUG_RECORD_PREFIX = "${FlagsFeature.LOG_TAG} "

internal fun FlagsDebugLogger.capturedDetails(event: String): Map<String, Any?> {
    val details = argumentCaptor<() -> Map<String, Any?>>()
    verify(this).event(eq(event), details.capture())
    return details.firstValue.invoke()
}

// The stub builds each record before it throws, so the record code runs as it does with a real sink.
internal fun InternalLogger.stubThrowingDebugRecordSink(message: String) {
    whenever(
        log(
            eq(InternalLogger.Level.DEBUG),
            eq(InternalLogger.Target.USER),
            any(),
            anyOrNull(),
            any(),
            anyOrNull()
        )
    ) doAnswer {
        it.getArgument<() -> String>(2).invoke()
        error(message)
    }
}
