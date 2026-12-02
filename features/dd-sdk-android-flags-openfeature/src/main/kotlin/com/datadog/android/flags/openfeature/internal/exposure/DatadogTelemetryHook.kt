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
        val datadogDetails = details.toDatadogDetails(ctx.type)
        // Successful evaluations can produce exposures, whose context is independent of the evaluation-event
        // privacy switch. Failed evaluations cannot, so avoid reading their attributes unless full evaluation
        // telemetry is permitted; a public context update can still be converting the context on another thread.
        val rootSucceeded = datadogDetails.errorCode == null && datadogDetails.reason != "ERROR"
        val includeAttributes = rootSucceeded ||
            datadogDetails.metadata.get(OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY) == true
        internalProxy.observeOpenFeatureEvaluation(
            ctx.ctx?.toDatadogObservationContext(experimentationOptOutEnabled, includeAttributes)
                ?: com.datadog.android.flags.model.EvaluationContext.EMPTY,
            datadogDetails
        )
    }

    private companion object {
        const val OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY = "__dd_observe_full_evaluation_data"
    }
}
