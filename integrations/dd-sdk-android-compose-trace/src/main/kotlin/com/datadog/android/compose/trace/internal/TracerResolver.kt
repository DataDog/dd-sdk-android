/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.compose.trace.internal

import com.datadog.android.Datadog
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.trace.DatadogTracing
import com.datadog.android.trace.GlobalDatadogTracer
import com.datadog.android.trace.api.tracer.DatadogTracer
import com.datadog.android.trace.api.tracer.NoOpDatadogTracer

internal const val WARNING_TRACING_DISABLED: String =
    "You used DatadogFirstRenderRoot, but the Tracing feature is not enabled on this SdkCore. " +
        "Compose first-render traces will not be sent."

internal fun resolveTracer(
    sdkCore: SdkCore,
    internalLogger: InternalLogger,
    defaultSdkCoreProvider: () -> SdkCore = { Datadog.getInstance() },
    globalTracerProvider: () -> DatadogTracer? = { GlobalDatadogTracer.getOrNull() },
    localTracerFactory: (SdkCore) -> DatadogTracer = { core ->
        DatadogTracing.newTracerBuilder(core).build()
    }
): DatadogTracer {
    val globalTracer = if (sdkCore === defaultSdkCoreProvider()) {
        globalTracerProvider()
    } else {
        null
    }

    return when {
        globalTracer != null -> globalTracer
        (sdkCore as? FeatureSdkCore)?.getFeature(Feature.TRACING_FEATURE_NAME) == null -> {
            internalLogger.log(
                level = InternalLogger.Level.WARN,
                target = InternalLogger.Target.USER,
                messageBuilder = { WARNING_TRACING_DISABLED },
                onlyOnce = true
            )
            NoOpDatadogTracer()
        }
        else -> localTracerFactory(sdkCore)
    }
}
