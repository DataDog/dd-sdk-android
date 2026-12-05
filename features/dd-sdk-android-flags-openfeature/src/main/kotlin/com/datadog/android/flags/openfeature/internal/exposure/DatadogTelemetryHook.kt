/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature.internal.exposure

import com.datadog.android.api.InternalLogger
import com.datadog.android.flags.DatadogFlagTelemetryClient
import com.datadog.android.flags.internal.model.DatadogEvaluationMetadata
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.openfeature.internal.adapters.toDatadogEvaluationContext
import com.datadog.android.flags.openfeature.internal.rehydrateEvaluationDetails
import com.datadog.android.internal.time.DefaultTimeProvider
import dev.openfeature.kotlin.sdk.FlagEvaluationDetails
import dev.openfeature.kotlin.sdk.Hook
import dev.openfeature.kotlin.sdk.HookContext

/**
 * Runs Datadog's shared telemetry processor from the final effective OpenFeature result.
 *
 * As a provider hook it runs in `finallyAfter`, after every `after` hook. An earlier hook failure is therefore
 * observed as an error/default result and cannot admit RUM or exposure telemetry.
 */
internal class DatadogTelemetryHook(
    private val telemetryClient: DatadogFlagTelemetryClient,
    private val decisions: ExposureDecisions,
    private val experimentationOptOutEnabled: Boolean,
    private val internalLogger: InternalLogger,
    private val telemetryEnabled: Boolean = true,
    private val fallbackTimestampMs: () -> Long = DefaultTimeProvider()::getDeviceTimestampMillis
) : Hook<Any> {
    override fun finallyAfter(ctx: HookContext<Any>, details: FlagEvaluationDetails<Any>, hints: Map<String, Any>) {
        // A non-Datadog FlagsClient uses the compatibility adapter, which has no telemetry implementation.
        // Return before parsing optional parent metadata or converting the possibly live context.
        if (!telemetryEnabled) return

        val decision = decisions.find(details)
        val extended = details.rehydrateEvaluationDetails(
            fallbackTimestampMs = fallbackTimestampMs(),
            warn = { warning ->
                internalLogger.log(InternalLogger.Level.WARN, InternalLogger.Target.TELEMETRY, { warning })
            }
        ).let { normalized ->
            normalized.copy(
                root = normalized.root.copy(
                    features = decision?.routedFeatures,
                    exposureCacheHit = decision?.cacheHit ?: details.metadata.getBoolean(
                        DatadogEvaluationMetadata.EXPOSURE_CACHE_HIT
                    )
                )
            )
        }
        val effectiveCacheHit = telemetryClient.processOpenFeatureTelemetry(
            extended,
            decision?.context
                ?: ctx.ctx?.toDatadogEvaluationContext(experimentationOptOutEnabled)
                ?: EvaluationContext.EMPTY
        )
        // Preserve the immutable evaluation-time verdict; only a stale evaluation can invalidate it.
        if (effectiveCacheHit == null) decision?.updateCacheHit(null)
    }
}
