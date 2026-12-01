/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature.internal.exposure

import com.datadog.android.flags._FlagsInternalProxy
import com.datadog.android.flags.openfeature.internal.adapters.toDatadogObservationContext
import dev.openfeature.kotlin.sdk.FlagEvaluationDetails
import dev.openfeature.kotlin.sdk.Hook
import dev.openfeature.kotlin.sdk.HookContext

/** Provider-owned final hook which observes the immutable evaluation result exactly once. */
internal class DatadogTelemetryHook(
    private val internalProxy: _FlagsInternalProxy,
    private val experimentationOptOutEnabled: Boolean
) : Hook<Any> {
    @Suppress("UnsafeThirdPartyFunctionCall")
    override fun finallyAfter(ctx: HookContext<Any>, details: FlagEvaluationDetails<Any>, hints: Map<String, Any>) {
        // Evaluations rejected by the provider's context-admission gate never reached the native evaluator.
        // They intentionally have no Datadog timestamp marker and therefore no native telemetry to finalize.
        if (details.metadata.getDouble(EVALUATED_AT_METADATA_KEY) == null &&
            details.metadata.getInt(EVALUATED_AT_METADATA_KEY) == null
        ) {
            return
        }
        internalProxy.observeOpenFeatureEvaluation(
            ctx.ctx?.toDatadogObservationContext(experimentationOptOutEnabled)
                ?: com.datadog.android.flags.model.EvaluationContext.EMPTY,
            details.toDatadogDetails(ctx.type)
        )
    }

    private companion object {
        const val EVALUATED_AT_METADATA_KEY = "__dd_eval_timestamp_ms"
    }
}
