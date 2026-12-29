/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.webview.internal.profiling

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.storage.DataWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.internal.rum.RumSessionState
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.webview.internal.WebViewEventConsumer
import com.datadog.android.webview.internal.rum.WebViewRumEventContextProvider
import com.google.gson.JsonObject

internal class WebViewProfilingEventConsumer(
    private val sdkCore: FeatureSdkCore,
    internal val dataWriter: DataWriter<WebViewProfileEvent>,
    private val contextProvider: WebViewRumEventContextProvider,
    internal val webViewProfilingEventMapper: WebViewProfilingEventMapper
) : WebViewEventConsumer<JsonObject> {

    override fun consume(event: JsonObject) {
        sdkCore.getFeature(Feature.WEB_PROFILING_FEATURE_NAME)
            ?.withWriteContext(
                withFeatureContexts = setOf(Feature.RUM_FEATURE_NAME)
            ) { datadogContext, writeScope ->
                if (datadogContext.trackingConsent != TrackingConsent.NOT_GRANTED) {
                    val rumContext = contextProvider.getRumContext(datadogContext)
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
        val PROFILING_EVENT_TYPES = setOf(PROFILE_KEY)
        const val JSON_PARSING_ERROR_MESSAGE =
            "The bundled web Profiling event could not be deserialized"
    }
}
