/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.tests.utils

import com.datadog.android.okhttp.DatadogInterceptor
import com.datadog.android.okhttp.configureDatadogInstrumentation
import com.datadog.android.rum.ExperimentalRumApi
import com.datadog.android.rum.configuration.RumNetworkInstrumentationConfiguration
import com.datadog.android.trace.ApmNetworkInstrumentationConfiguration
import com.datadog.android.trace.ExperimentalTraceApi
import okhttp3.OkHttpClient

/** The two ways to track the requests of an [OkHttpClient] with RUM and distributed tracing. */
@OptIn(ExperimentalTraceApi::class, ExperimentalRumApi::class)
internal enum class InstrumentationPath {
    DATADOG_INTERCEPTOR {
        override fun buildClient(
            builder: OkHttpClient.Builder,
            sdkInstanceName: String,
            tracedHosts: List<String>,
            traceSampleRate: Float
        ): OkHttpClient = builder
            .addInterceptor(
                DatadogInterceptor.Builder(tracedHosts)
                    .setSdkInstanceName(sdkInstanceName)
                    .setTraceSampleRate(traceSampleRate)
                    .build()
            )
            .build()
    },

    RUM_NETWORK_INSTRUMENTATION {
        override fun buildClient(
            builder: OkHttpClient.Builder,
            sdkInstanceName: String,
            tracedHosts: List<String>,
            traceSampleRate: Float
        ): OkHttpClient = builder
            .configureDatadogInstrumentation(
                rumInstrumentationConfiguration = RumNetworkInstrumentationConfiguration()
                    .setSdkInstanceName(sdkInstanceName),
                apmInstrumentationConfiguration = ApmNetworkInstrumentationConfiguration(tracedHosts)
                    .setSdkInstanceName(sdkInstanceName)
                    .setTraceSampleRate(traceSampleRate)
                    .setHeaderPropagationOnly()
            )
            .build()
    };

    abstract fun buildClient(
        builder: OkHttpClient.Builder,
        sdkInstanceName: String,
        tracedHosts: List<String>,
        traceSampleRate: Float
    ): OkHttpClient
}
