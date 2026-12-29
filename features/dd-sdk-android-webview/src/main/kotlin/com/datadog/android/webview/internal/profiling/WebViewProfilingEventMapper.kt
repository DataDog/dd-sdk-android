/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.webview.internal.profiling

import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.rum.RumContext
import com.google.gson.JsonObject

internal class WebViewProfilingEventMapper(
    private val internalLogger: InternalLogger
) {

    @Throws(
        ClassCastException::class,
        IllegalStateException::class,
        UnsupportedOperationException::class
    )
    fun mapEvent(
        event: JsonObject,
        rumContext: RumContext
    ): WebViewProfileEvent? {
        val profile = extractJsonObject(event, PROFILE_KEY_NAME, MISSING_PROFILE_ERROR_MESSAGE)
        val trace = if (profile != null) {
            extractJsonObject(event, TRACE_KEY_NAME, MISSING_TRACE_ERROR_MESSAGE)
        } else {
            null
        }
        return if (profile != null && trace != null) {
            val application = profile.getAsJsonObject(APPLICATION_KEY_NAME) ?: JsonObject()
            val session = profile.getAsJsonObject(SESSION_KEY_NAME) ?: JsonObject()
            application.addProperty(ID_KEY_NAME, rumContext.applicationId)
            session.addProperty(ID_KEY_NAME, rumContext.sessionId)
            profile.add(APPLICATION_KEY_NAME, application)
            profile.add(SESSION_KEY_NAME, session)
            WebViewProfileEvent(profile = profile, trace = trace)
        } else {
            null
        }
    }

    private fun extractJsonObject(
        event: JsonObject,
        key: String,
        missingErrorMessage: String
    ): JsonObject? {
        val element = event.get(key)
        return if (element != null && element.isJsonObject) {
            element.asJsonObject
        } else {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
                { missingErrorMessage },
                onlyOnce = true
            )
            null
        }
    }

    companion object {
        internal const val PROFILE_KEY_NAME = "profile"
        internal const val TRACE_KEY_NAME = "trace"
        internal const val APPLICATION_KEY_NAME = "application"
        internal const val SESSION_KEY_NAME = "session"
        internal const val ID_KEY_NAME = "id"

        internal const val MISSING_PROFILE_ERROR_MESSAGE =
            "The bundled web Profiling event is missing a valid profile object."
        internal const val MISSING_TRACE_ERROR_MESSAGE =
            "The bundled web Profiling event is missing a valid trace object."
    }
}
