/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.webview.internal.profiling

import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.feature.StorageBackedFeature
import com.datadog.android.api.storage.DataWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.internal.rum.RumSessionState
import com.datadog.android.internal.rum.rumContext
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.webview.internal.WebViewEventConsumer
import com.google.gson.JsonObject

internal class WebViewProfilingEventConsumer(
    private val sdkCore: FeatureSdkCore,
    internal val webViewProfilingEventMapper: WebViewProfilingEventMapper
) : WebViewEventConsumer<JsonObject> {

    @WorkerThread
    override fun consume(event: JsonObject) {
        val webProfilingFeature = resolveProfilingFeature() ?: return
        val dataWriter = resolveDataWriter(webProfilingFeature) ?: return
        // make sure we send a noop event to the RumSessionScope to refresh the session if needed
        sdkCore.getFeature(Feature.RUM_FEATURE_NAME)?.sendEvent(
            mapOf(
                WEB_VIEW_INGESTED_NOTIFICATION_TYPE_KEY to WEB_VIEW_INGESTED_NOTIFICATION_TYPE
            )
        )
        webProfilingFeature.withWriteContext(
            withFeatureContexts = setOf(Feature.RUM_FEATURE_NAME)
        ) { datadogContext, writeScope ->
            if (datadogContext.trackingConsent != TrackingConsent.NOT_GRANTED) {
                val rumContext = resolveRumContext(datadogContext)
                if (rumContext != null && rumContext.sessionState == RumSessionState.TRACKED) {
                    writeScope {
                        map(event, rumContext)?.let { mappedEvent ->
                            dataWriter.write(it, mappedEvent, EventType.DEFAULT)
                        }
                    }
                }
            }
        }
    }

    private fun resolveProfilingFeature(): FeatureScope? {
        return synchronized(sdkCore) {
            sdkCore.getFeature(Feature.WEB_PROFILING_FEATURE_NAME) ?: run {
                if (sdkCore.getFeature(Feature.RUM_FEATURE_NAME) == null) {
                    null
                } else {
                    sdkCore.registerFeature(
                        WebViewProfilingFeature(
                            WebViewProfilingRequestFactory(sdkCore.internalLogger)
                        )
                    )
                    sdkCore.getFeature(Feature.WEB_PROFILING_FEATURE_NAME)
                }
            }
        }
    }

    private fun resolveDataWriter(
        webProfilingFeatureScope: FeatureScope
    ): DataWriter<WebViewProfileEvent>? {
        return (
            webProfilingFeatureScope.unwrap<StorageBackedFeature>() as? WebViewProfilingFeature
            )?.dataWriter
    }

    private fun resolveRumContext(datadogContext: DatadogContext): RumContext? {
        val rumContext = datadogContext.featuresContext[Feature.RUM_FEATURE_NAME]?.rumContext()
        return if (rumContext == null ||
            rumContext.applicationId == RumContext.NULL_UUID ||
            rumContext.sessionId == RumContext.NULL_UUID
        ) {
            null
        } else {
            rumContext
        }
    }

    private fun map(
        event: JsonObject,
        rumContext: RumContext
    ): WebViewProfileEvent? {
        try {
            return webViewProfilingEventMapper.mapEvent(event, rumContext)
        } catch (e: ClassCastException) {
            logMappingError(e)
        } catch (e: IllegalStateException) {
            logMappingError(e)
        } catch (e: UnsupportedOperationException) {
            logMappingError(e)
        }
        return null
    }

    private fun logMappingError(throwable: Throwable) {
        sdkCore.internalLogger.log(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            { JSON_PARSING_ERROR_MESSAGE },
            throwable,
            onlyOnce = true
        )
    }

    companion object {
        private const val PROFILE_KEY = "profile"
        private const val WEB_VIEW_INGESTED_NOTIFICATION_TYPE_KEY = "type"
        private const val WEB_VIEW_INGESTED_NOTIFICATION_TYPE = "web_view_ingested_notification"
        val PROFILING_EVENT_TYPES = setOf(PROFILE_KEY)
        const val JSON_PARSING_ERROR_MESSAGE =
            "The bundled web Profiling event could not be deserialized"
    }
}
