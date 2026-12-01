/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.compose.trace.internal

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.SdkCore
import com.datadog.android.trace.GlobalDatadogTracer
import com.datadog.android.trace.api.tracer.DatadogTracer
import com.datadog.android.trace.api.tracer.NoOpDatadogTracer
import com.datadog.android.trace.internal._TraceInternalProxy

internal const val WARNING_TRACING_DISABLED: String =
    "You used DatadogFirstRenderRoot, but the Tracing feature is not enabled on this SdkCore. " +
        "Compose first-render traces will not be sent."

internal fun resolveTracer(
    sdkCore: SdkCore,
    internalLogger: InternalLogger,
    explicitTracer: DatadogTracer? = null,
    globalTracerProvider: () -> DatadogTracer? = { GlobalDatadogTracer.getOrNull() },
    tracerSdkCoreProvider: (DatadogTracer) -> SdkCore? = { _TraceInternalProxy.getSdkCore(it) },
    coreScopedTracerProvider: (SdkCore) -> DatadogTracer? = {
        _TraceInternalProxy.getOrCreateDefaultTracer(it)
    }
): DatadogTracer {
    val globalTracer = if (explicitTracer == null) globalTracerProvider() else null
    return when {
        explicitTracer != null -> explicitTracer
        globalTracer != null && tracerSdkCoreProvider(globalTracer) === sdkCore -> globalTracer
        else -> coreScopedTracerProvider(sdkCore) ?: run {
            internalLogger.log(
                level = InternalLogger.Level.WARN,
                target = InternalLogger.Target.USER,
                messageBuilder = { WARNING_TRACING_DISABLED },
                onlyOnce = true
            )
            NoOpDatadogTracer()
        }
    }
}
