/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal.remote

import android.content.Context
import androidx.annotation.WorkerThread
import com.datadog.android.DatadogSite
import com.datadog.android._InternalProxy
import com.datadog.android.api.InternalLogger
import com.datadog.android.core.internal.SdkCoreRegistry
import com.datadog.android.core.internal.Sha256HashGenerator
import com.datadog.android.core.internal.persistence.file.FileReaderWriter
import com.datadog.android.core.internal.persistence.file.deleteSafe
import com.datadog.android.core.internal.persistence.file.existsSafe
import com.datadog.android.core.internal.persistence.file.mkdirsSafe
import com.datadog.android.core.internal.persistence.file.readTextSafe
import com.datadog.android.core.internal.remote.model.RemoteConfigLastUsedRecord
import com.datadog.android.internal.telemetry.TelemetryContext
import com.datadog.android.internal.utils.allowThreadDiskReads
import com.google.gson.JsonParseException
import java.io.File

/**
 * Reads the remote configuration document stored by the last store-only initialization of an SDK
 * instance, before the SDK is initialized. Used by cross-platform wrappers, which apply the
 * document themselves.
 *
 * The "last-used" record ([RemoteConfigLastUsedRecord]) holds the RC ID, site and core storage
 * folder name of that initialization. The default instance's record has a fixed name, so reading it
 * needs no hashing; the document is read from `cacheDir/<folder>/<rcId>.json`.
 */
internal object RemoteConfigCacheReader {

    @WorkerThread
    fun writeLastUsed(
        cacheDir: File,
        instanceName: String?,
        rcId: String,
        site: DatadogSite,
        folderName: String,
        internalLogger: InternalLogger
    ) {
        val file = lastUsedFile(cacheDir, instanceName) ?: return
        file.parentFile?.mkdirsSafe(internalLogger)
        val record = RemoteConfigLastUsedRecord(id = rcId, site = site.siteName, folder = folderName).toJson()
        FileReaderWriter.create(internalLogger, null).writeData(
            file = file,
            data = record.toString().toByteArray(Charsets.UTF_8),
            append = false,
            telemetryContext = TelemetryContext(featureName = RemoteConfigServiceImpl.REMOTE_CONFIG_FEATURE_NAME)
        )
    }

    @WorkerThread
    fun deleteLastUsed(cacheDir: File, instanceName: String?, internalLogger: InternalLogger) {
        val file = lastUsedFile(cacheDir, instanceName) ?: return
        if (file.existsSafe(internalLogger)) {
            file.deleteSafe(internalLogger)
        }
    }

    fun readLastUsed(
        context: Context,
        instanceName: String?,
        internalLogger: InternalLogger
    ): _InternalProxy._RemoteConfigurationSnapshot? {
        // Wrappers may call this on the main thread before init: one small record and one document.
        @Suppress("ThreadSafety")
        return allowThreadDiskReads {
            try {
                readLastUsedOrNull(context.cacheDir, instanceName, internalLogger)
            } catch (e: SecurityException) {
                logReadError(internalLogger, e)
            } catch (e: JsonParseException) {
                logReadError(internalLogger, e)
            } catch (e: UnsupportedOperationException) {
                // Thrown by the generated model's .asString when a field is a JSON null or an object
                logReadError(internalLogger, e)
            }
        }
    }

    @Suppress("ReturnCount")
    private fun readLastUsedOrNull(
        cacheDir: File,
        instanceName: String?,
        internalLogger: InternalLogger
    ): _InternalProxy._RemoteConfigurationSnapshot? {
        val recordText = lastUsedFile(cacheDir, instanceName)
            ?.readTextSafe(internalLogger = internalLogger) ?: return null
        val record = RemoteConfigLastUsedRecord.fromJson(recordText)
        if (record.id.isBlank() || record.folder.isBlank()) return null
        val site = DatadogSite.entries.firstOrNull { it.siteName == record.site } ?: return null
        val documentFile = File(File(cacheDir, record.folder), "${record.id}.json")
        val document = documentFile.readTextSafe(internalLogger = internalLogger)
        if (document.isNullOrEmpty()) return null
        return _InternalProxy._RemoteConfigurationSnapshot(
            remoteConfigurationId = record.id,
            site = site.siteName,
            document = document
        )
    }

    private fun lastUsedFile(cacheDir: File, instanceName: String?): File? {
        // The default instance is null for wrappers and DEFAULT_INSTANCE_NAME inside core: same record.
        val fileName = if (instanceName == null || instanceName == SdkCoreRegistry.DEFAULT_INSTANCE_NAME) {
            DEFAULT_RECORD_NAME
        } else {
            Sha256HashGenerator().generate(instanceName) ?: return null
        }
        return File(File(cacheDir, LAST_USED_DIR_NAME), "$fileName.json")
    }

    private fun logReadError(internalLogger: InternalLogger, e: Exception): Nothing? {
        internalLogger.log(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            { ERROR_READ_LAST_USED },
            e
        )
        return null
    }

    private const val LAST_USED_DIR_NAME = "datadog-rc"
    private const val DEFAULT_RECORD_NAME = "default"
    internal const val ERROR_READ_LAST_USED = "Failed to read the last-used remote configuration"
}
