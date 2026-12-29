/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.timeseries.provider

import androidx.annotation.WorkerThread
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.rum.internal.timeseries.MemorySnapshot
import com.datadog.android.rum.internal.vitals.ProcStatmReader
import com.datadog.android.rum.internal.vitals.ProcStatusReader

/**
 * Reads the memory of the current process.
 *
 * The footprint is the anonymous resident memory plus the swapped-out memory, which is also
 * reported as the non-resident portion. The anonymous resident memory comes from the status file,
 * or from the statm file on kernels that don't report it in the status file (before 4.5). A
 * missing swapped-out memory means that nothing is swapped out.
 */
internal class MemoryDatapointReader(
    private val procStatusReader: ProcStatusReader,
    private val procStatmReader: ProcStatmReader,
    timeProvider: TimeProvider,
    override val intervalMs: Long
) : DataPointsReader<MemorySnapshot>(timeProvider) {

    @WorkerThread
    override fun readValue(): MemorySnapshot? {
        val statusMemory = procStatusReader.readMemory()
        val anonymousResidentKib = statusMemory?.anonymousResidentKib
            ?: procStatmReader.readAnonymousResidentKib()
        return anonymousResidentKib?.let {
            // No fallback: VmSwap is reported since kernel 2.6.34, older than any supported
            // device, and the statm file has no swap field.
            val swappedKib = statusMemory?.swappedKib ?: 0L
            MemorySnapshot(footprintKib = it + swappedKib, nonResidentKib = swappedKib)
        }
    }
}
