/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.vitals

import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.core.internal.persistence.file.canReadSafe
import com.datadog.android.core.internal.persistence.file.existsSafe
import com.datadog.android.core.internal.persistence.file.readLinesSafe
import java.io.File

/**
 * Reads the memory of the current process from the `/proc/self/status` file.
 *
 * The kernel prints these fields in kibibytes (1024 bytes), even though it labels them `kB`
 * (see `task_mem()` in `fs/proc/task_mmu.c`).
 * cf. documentation https://man7.org/linux/man-pages/man5/proc_pid_status.5.html
 */
internal class ProcStatusReader(
    private val internalLogger: InternalLogger,
    internal val statusFile: File = STATUS_FILE
) {

    /**
     * Reads the memory fields in a single pass over the file, so that they describe the same moment.
     *
     * @return the memory fields, or `null` if the file can't be read.
     */
    @WorkerThread
    fun readMemory(): Memory? {
        if (!statusFile.existsSafe(internalLogger) || !statusFile.canReadSafe(internalLogger)) {
            return null
        }
        return statusFile.readLinesSafe(internalLogger = internalLogger)?.let { parseMemory(it) }
    }

    private fun parseMemory(lines: List<String>): Memory {
        var residentKib: Long? = null
        var anonymousResidentKib: Long? = null
        var swappedKib: Long? = null
        for (line in lines) {
            when (line.substringBefore(':')) {
                VM_RSS_KEY -> residentKib = parseValueKib(line)
                RSS_ANON_KEY -> anonymousResidentKib = parseValueKib(line)
                VM_SWAP_KEY -> swappedKib = parseValueKib(line)
            }
        }
        return Memory(
            residentKib = residentKib,
            anonymousResidentKib = anonymousResidentKib,
            swappedKib = swappedKib
        )
    }

    private fun parseValueKib(line: String): Long? = line.substringAfter(':')
        .trim()
        .removeSuffix(UNIT_SUFFIX)
        .toLongOrNull()

    /**
     * Memory fields of the status file, in kibibytes. A field is `null` if it's missing or unparsable.
     *
     * @param residentKib the resident memory (`VmRSS`).
     * @param anonymousResidentKib the anonymous resident memory (`RssAnon`), which kernels before
     * 4.5 don't report.
     * @param swappedKib the swapped-out memory (`VmSwap`).
     */
    internal data class Memory(
        val residentKib: Long?,
        val anonymousResidentKib: Long?,
        val swappedKib: Long?
    )

    internal companion object {
        val STATUS_FILE = File("/proc/self/status")

        private const val RSS_ANON_KEY = "RssAnon"
        private const val VM_RSS_KEY = "VmRSS"
        private const val VM_SWAP_KEY = "VmSwap"
        private const val UNIT_SUFFIX = " kB"
    }
}
