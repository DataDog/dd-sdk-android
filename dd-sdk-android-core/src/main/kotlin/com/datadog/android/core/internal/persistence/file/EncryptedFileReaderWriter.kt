/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal.persistence.file

import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.telemetry.TelemetryContext
import com.datadog.android.security.Encryption
import java.io.File

internal class EncryptedFileReaderWriter(
    internal val encryption: Encryption,
    internal val delegate: FileReaderWriter,
    private val internalLogger: InternalLogger
) : FileReaderWriter by delegate {

    @Suppress("ReturnCount")
    @WorkerThread
    override fun writeData(
        file: File,
        data: ByteArray,
        append: Boolean,
        telemetryContext: TelemetryContext
    ): Boolean {
        if (append) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.MAINTAINER,
                { APPEND_MODE_NOT_SUPPORTED_MESSAGE }
            )
            return false
        }

        val encryptedData = encryption.encrypt(data)

        if (data.isNotEmpty() && encryptedData.isEmpty()) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.USER,
                { BAD_ENCRYPTION_RESULT_MESSAGE }
            )
            return false
        }

        return delegate.writeData(file, encryptedData, append, telemetryContext)
    }

    @WorkerThread
    override fun readData(
        file: File,
        telemetryContext: TelemetryContext
    ): ByteArray {
        val encryptedData = delegate.readData(file, telemetryContext)
        if (encryptedData.isEmpty()) {
            return encryptedData
        }
        return try {
            encryption.decrypt(encryptedData)
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
                { DECRYPTION_FAILED_MESSAGE },
                throwable = e,
                onlyOnce = true,
                additionalProperties = telemetryContext.asAttributesMap(bytesLost = encryptedData.size)
            )
            ByteArray(0)
        }
    }

    companion object {
        internal const val BAD_ENCRYPTION_RESULT_MESSAGE = "Encryption of non-empty data produced" +
            " empty result, aborting write operation."
        internal const val APPEND_MODE_NOT_SUPPORTED_MESSAGE = "Append mode is not supported," +
            " use EncryptedBatchFileReaderWriter instead."
        internal const val DECRYPTION_FAILED_MESSAGE = "Decryption of file data failed," +
            " returning empty data."
    }
}
