/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.ndk.internal

import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.core.internal.persistence.Deserializer
import com.datadog.android.core.internal.persistence.file.existsSafe
import com.datadog.android.core.internal.persistence.file.listFilesSafe
import com.datadog.android.core.internal.persistence.file.readTextSafe
import com.datadog.android.core.internal.utils.executeSafe
import com.google.gson.JsonObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ExecutorService

internal class DatadogNdkCrashHandler(
    storageDir: File,
    private val dataPersistenceExecutorService: ExecutorService,
    private val ndkCrashLogDeserializer: Deserializer<String, NdkCrashLog>,
    private val internalLogger: InternalLogger,
    private val lastRumViewEventProvider: () -> JsonObject?,
    internal val nativeCrashSourceType: String = "ndk"
) : NdkCrashHandler {

    internal val ndkCrashDataDirectory: File = File(storageDir, NDK_CRASH_REPORTS_FOLDER_NAME)

    internal var lastRumViewEvent: JsonObject? = null
    internal var lastNdkCrashLog: NdkCrashLog? = null

    // region NdkCrashHandler

    override fun prepareData() {
        dataPersistenceExecutorService.executeSafe("NDK crash check", internalLogger) {
            readCrashData()
        }
    }

    override fun handleNdkCrash(sdkCore: FeatureSdkCore) {
        dataPersistenceExecutorService.executeSafe("NDK crash report ", internalLogger) {
            val ndkCrashLog = lastNdkCrashLog ?: return@executeSafe
            val lastViewEvent = lastRumViewEvent
            if (lastViewEvent != null) {
                sendCrashRumEvent(sdkCore, ndkCrashLog, lastViewEvent)
            }
            lastRumViewEvent = null
            lastNdkCrashLog = null
        }
    }

    // endregion

    // region Internal

    @Suppress("NestedBlockDepth")
    @WorkerThread
    private fun readCrashData() {
        if (!ndkCrashDataDirectory.existsSafe(internalLogger)) {
            return
        }
        try {
            lastRumViewEvent = lastRumViewEventProvider()

            ndkCrashDataDirectory.listFilesSafe(internalLogger)?.forEach { file ->
                when (file.name) {
                    // TODO RUM-639 Data from NDK should be also encrypted
                    CRASH_DATA_FILE_NAME ->
                        lastNdkCrashLog =
                            file.readTextSafe(internalLogger = internalLogger)?.let {
                                ndkCrashLogDeserializer.deserialize(it)
                            }
                }
            }
        } catch (e: SecurityException) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
                { ERROR_READ_NDK_DIR },
                e
            )
        } finally {
            clearCrashLog()
        }
    }

    @WorkerThread
    private fun sendCrashRumEvent(
        sdkCore: FeatureSdkCore,
        ndkCrashLog: NdkCrashLog,
        lastViewEvent: JsonObject
    ) {
        val rumFeature = sdkCore.getFeature(Feature.RUM_FEATURE_NAME)
        if (rumFeature != null) {
            rumFeature.sendEvent(
                mapOf(
                    "type" to "ndk_crash",
                    "sourceType" to nativeCrashSourceType,
                    "timestamp" to ndkCrashLog.timestamp,
                    "timeSinceAppStartMs" to ndkCrashLog.timeSinceAppStartMs,
                    "signalName" to ndkCrashLog.signalName,
                    "stacktrace" to ndkCrashLog.stacktrace,
                    "message" to LOG_CRASH_MSG.format(Locale.US, ndkCrashLog.signalName),
                    "lastViewEvent" to lastViewEvent
                )
            )
        } else {
            internalLogger.log(
                InternalLogger.Level.INFO,
                InternalLogger.Target.USER,
                { INFO_RUM_FEATURE_NOT_REGISTERED }
            )
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun clearCrashLog() {
        if (ndkCrashDataDirectory.existsSafe(internalLogger)) {
            try {
                ndkCrashDataDirectory.listFilesSafe(internalLogger)
                    ?.forEach { it.deleteRecursively() }
            } catch (e: Throwable) {
                internalLogger.log(
                    InternalLogger.Level.ERROR,
                    listOf(
                        InternalLogger.Target.MAINTAINER,
                        InternalLogger.Target.TELEMETRY
                    ),
                    {
                        "Unable to clear the NDK crash report file:" +
                            " ${ndkCrashDataDirectory.absolutePath}"
                    },
                    e
                )
            }
        }
    }

    // endregion

    companion object {

        internal const val CRASH_DATA_FILE_NAME = "crash_log"

        internal const val LOG_CRASH_MSG = "NDK crash detected with signal: %s"
        internal const val ERROR_READ_NDK_DIR = "Error while trying to read the NDK crash directory"

        internal const val INFO_RUM_FEATURE_NOT_REGISTERED =
            "RUM feature is not registered, won't report NDK crash info as RUM error."

        private const val STORAGE_VERSION = 2

        internal const val NDK_CRASH_REPORTS_FOLDER_NAME = "ndk_crash_reports_v$STORAGE_VERSION"
    }
}
