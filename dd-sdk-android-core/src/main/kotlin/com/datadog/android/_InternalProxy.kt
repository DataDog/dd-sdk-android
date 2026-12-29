/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android

import android.content.Context
import androidx.annotation.FloatRange
import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.core.configuration.Configuration
import com.datadog.android.core.internal.DatadogCore
import com.datadog.android.core.internal.remote.RemoteConfigCacheReader
import com.datadog.android.internal.telemetry.InternalTelemetryEvent
import com.datadog.android.lint.InternalApi

/**
 * This class exposes internal methods that are used by other Datadog modules and cross-platform
 * frameworks. It is not meant for public use.
 *
 * DO NOT USE this class or its methods if you are not working on the internals of the Datadog SDK
 * or one of the cross-platform frameworks.
 *
 * Methods, members, and functionality of this class  are subject to change without notice, as they
 * are not considered part of the public interface of the Datadog SDK.
 */
@InternalApi
@Suppress(
    "UndocumentedPublicClass",
    "UndocumentedPublicFunction",
    "UndocumentedPublicProperty",
    "ClassName",
    "ClassNaming",
    "VariableNaming"
)
class _InternalProxy internal constructor(
    private val sdkCore: SdkCore
) {
    @Suppress("StringLiteralDuplication")
    class _TelemetryProxy internal constructor(private val sdkCore: SdkCore) {

        private val rumFeature: FeatureScope?
            get() {
                return (sdkCore as? FeatureSdkCore)?.getFeature(Feature.RUM_FEATURE_NAME)
            }

        @JvmOverloads
        fun debug(message: String, additionalProperties: Map<String, Any?>? = null) {
            val telemetryEvent = InternalTelemetryEvent.Log.Debug(
                message = message,
                additionalProperties = additionalProperties
            )
            rumFeature?.sendEvent(telemetryEvent)
        }

        fun error(message: String, throwable: Throwable? = null) {
            val telemetryEvent = InternalTelemetryEvent.Log.Error(
                message = message,
                error = throwable
            )
            rumFeature?.sendEvent(telemetryEvent)
        }

        fun error(message: String, stack: String?, kind: String?) {
            val telemetryEvent = InternalTelemetryEvent.Log.Error(
                message = message,
                stacktrace = stack,
                kind = kind
            )
            rumFeature?.sendEvent(telemetryEvent)
        }
    }

    class _RemoteConfigurationSnapshot internal constructor(
        val remoteConfigurationId: String,
        val site: String,
        val document: String
    )

    @Suppress("PropertyName")
    val _telemetry: _TelemetryProxy = _TelemetryProxy(sdkCore)

    fun setMetricTelemetrySampleRateBypass(
        @FloatRange(from = 0.0, to = 100.0) sampleRate: Float
    ) {
        (sdkCore as? DatadogCore)?.coreFeature?.metricTelemetrySampleRateBypass = sampleRate
    }

    fun setCustomAppVersion(version: String) {
        val coreFeature = (sdkCore as? DatadogCore)?.coreFeature
        coreFeature?.packageVersionProvider?.version = version
    }

    @WorkerThread
    fun flushAndShutdownExecutors() {
        Datadog.flushAndShutdownExecutors()
    }

    companion object {
        // TODO RUM-368 Expose it as public API? Needed for the integration tests at least,
        //  because OkHttp MockWebServer is HTTP based
        fun allowClearTextHttp(builder: Configuration.Builder): Configuration.Builder {
            return builder.allowClearTextHttp()
        }

        fun setRemoteConfigurationStoreOnly(builder: Configuration.Builder, applied: Boolean): Configuration.Builder {
            return builder.setRemoteConfigurationStoreOnly(applied)
        }

        fun readLastUsedRemoteConfiguration(context: Context, instanceName: String?): _RemoteConfigurationSnapshot? {
            return RemoteConfigCacheReader.readLastUsed(context, instanceName, InternalLogger.UNBOUND)
        }
    }
}
