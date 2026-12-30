/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.tests.utils

import com.datadog.android.okhttp.DatadogInterceptor
import okhttp3.OkHttpClient

/** The ways to track the requests of an [OkHttpClient] with RUM and distributed tracing. */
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
    };

    abstract fun buildClient(
        builder: OkHttpClient.Builder,
        sdkInstanceName: String,
        tracedHosts: List<String>,
        traceSampleRate: Float
    ): OkHttpClient
}
