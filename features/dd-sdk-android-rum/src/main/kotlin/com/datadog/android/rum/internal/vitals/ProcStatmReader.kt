/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.vitals

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.core.internal.persistence.file.canReadSafe
import com.datadog.android.core.internal.persistence.file.existsSafe
import com.datadog.android.core.internal.persistence.file.readTextSafe
import java.io.File

/**
 * Reads the page counters of the current process from the `/proc/self/statm` file.
 *
 * The kernel documents `resident` as `VmRSS` and `shared` as `RssFile` + `RssShmem` of the
 * status file, so `resident` minus `shared` is `RssAnon`, which the status file reports only
 * since kernel 4.5.
 * cf. documentation https://docs.kernel.org/filesystems/proc.html (tables 1-2 and 1-3)
 * and https://man7.org/linux/man-pages/man5/proc_pid_statm.5.html
 */
internal class ProcStatmReader(
    private val internalLogger: InternalLogger,
    internal val statmFile: File = STATM_FILE,
    pageSizeBytesProvider: () -> Long = { readPageSizeBytes(internalLogger) }
) {

    private val pageSizeBytes: Long by lazy { pageSizeBytesProvider() }

    /**
     * Reads the anonymous resident memory.
     *
     * @return the anonymous resident memory in kibibytes, or `null` if the file can't be read or
     * parsed, or if the page size is unknown.
     */
    @WorkerThread
    fun readAnonymousResidentKib(): Long? {
        if (pageSizeBytes <= 0L || !statmFile.existsSafe(internalLogger) || !statmFile.canReadSafe(internalLogger)) {
            return null
        }
        return statmFile.readTextSafe(internalLogger = internalLogger)
            ?.trim()
            ?.split(' ')
            ?.let { anonymousResidentPages(it) }
            ?.let { it * pageSizeBytes / BYTES_IN_KIB }
    }

    private fun anonymousResidentPages(pages: List<String>): Long? {
        val residentPages = pages.getOrNull(RESIDENT_IDX)?.toLongOrNull()
        val sharedPages = pages.getOrNull(SHARED_IDX)?.toLongOrNull()
        return if (residentPages != null && sharedPages != null && sharedPages <= residentPages) {
            residentPages - sharedPages
        } else {
            null
        }
    }

    internal companion object {
        val STATM_FILE = File("/proc/self/statm")

        private const val RESIDENT_IDX = 1
        private const val SHARED_IDX = 2
        private const val BYTES_IN_KIB = 1024L
        private const val UNKNOWN_PAGE_SIZE = -1L

        private fun readPageSizeBytes(internalLogger: InternalLogger): Long {
            return try {
                Os.sysconf(OsConstants._SC_PAGESIZE)
            } catch (e: ErrnoException) {
                internalLogger.log(
                    InternalLogger.Level.ERROR,
                    listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
                    { "Unable to read the memory page size" },
                    e
                )
                UNKNOWN_PAGE_SIZE
            }
        }
    }
}
