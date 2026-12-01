/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.trace

import com.datadog.android.Datadog
import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.trace.internal.ClientStatsFeature
import com.datadog.android.trace.internal.TracingFeature

/**
 * An entry point to Datadog Traces feature.
 */
object Trace {

    /**
     * Enables a Traces feature based on the configuration provided.
     *
     * @param traceConfiguration Configuration to use for the feature.
     * @param sdkCore SDK instance to register feature in. If not provided, default SDK instance
     * will be used.
     */
    @JvmOverloads
    @JvmStatic
    fun enable(traceConfiguration: TraceConfiguration, sdkCore: SdkCore = Datadog.getInstance()) {
        val featureSdkCore = sdkCore as FeatureSdkCore
        featureSdkCore.getFeature(Feature.TRACING_FEATURE_NAME)
            ?.unwrap<TracingFeature>()
            ?.stopDefaultTracer()

        val tracingFeature = TracingFeature(
            sdkCore = featureSdkCore,
            customEndpointUrl = traceConfiguration.customEndpointUrl,
            spanEventMapper = traceConfiguration.eventMapper,
            networkInfoEnabled = traceConfiguration.networkInfoEnabled,
            clientSideStatsEnabled = traceConfiguration.statsComputationEnabled
        )

        featureSdkCore.registerFeature(tracingFeature)

        if (traceConfiguration.statsComputationEnabled) {
            val stats = ClientStatsFeature(
                sdkCore = featureSdkCore,
                customEndpointUrl = traceConfiguration.customStatsEndpointUrl,
                spanEventMapper = traceConfiguration.eventMapper,
                networkInfoEnabled = traceConfiguration.networkInfoEnabled
            )

            featureSdkCore.registerFeature(stats)
        }
    }
}
