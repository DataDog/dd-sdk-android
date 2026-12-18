/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.timeseries.provider

import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.rum.internal.timeseries.MemorySnapshot
import com.datadog.android.rum.internal.vitals.ProcStatmReader
import com.datadog.android.rum.internal.vitals.ProcStatusReader
import com.datadog.android.rum.utils.forge.Configurator
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.TimeUnit

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class MemoryDatapointReaderTest {

    private lateinit var testedReader: MemoryDatapointReader

    @Mock
    lateinit var mockProcStatusReader: ProcStatusReader

    @Mock
    lateinit var mockProcStatmReader: ProcStatmReader

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @LongForgery(min = 1L)
    var fakeTimestampMs: Long = 0L

    @LongForgery(min = 1L)
    var fakeIntervalMs: Long = 0L

    @LongForgery(min = 0L, max = MAX_MEMORY_KIB)
    var fakeVmRssKib: Long = 0L

    @LongForgery(min = 0L, max = MAX_MEMORY_KIB)
    var fakeRssAnonKib: Long = 0L

    @LongForgery(min = 0L, max = MAX_MEMORY_KIB)
    var fakeStatmAnonymousResidentKib: Long = 0L

    @LongForgery(min = 0L, max = MAX_MEMORY_KIB)
    var fakeVmSwapKib: Long = 0L

    @BeforeEach
    fun `set up`() {
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn fakeTimestampMs
        testedReader = MemoryDatapointReader(
            procStatusReader = mockProcStatusReader,
            procStatmReader = mockProcStatmReader,
            timeProvider = mockTimeProvider,
            intervalMs = fakeIntervalMs
        )
    }

    @Test
    fun `M return RssAnon plus VmSwap W read() { RssAnon available }`() {
        // Given
        whenever(mockProcStatusReader.readMemory()) doReturn ProcStatusReader.Memory(
            residentKib = fakeVmRssKib,
            anonymousResidentKib = fakeRssAnonKib,
            swappedKib = fakeVmSwapKib
        )

        // When
        val result = testedReader.read()

        // Then
        checkNotNull(result)
        assertThat(result.deviceTimestampNs).isEqualTo(TimeUnit.MILLISECONDS.toNanos(fakeTimestampMs))
        assertThat(result.value).isEqualTo(
            MemorySnapshot(footprintKib = fakeRssAnonKib + fakeVmSwapKib, nonResidentKib = fakeVmSwapKib)
        )
        verifyNoInteractions(mockProcStatmReader)
    }

    @Test
    fun `M return statm anonymous resident plus VmSwap W read() { RssAnon missing }`() {
        // Given
        whenever(mockProcStatusReader.readMemory()) doReturn ProcStatusReader.Memory(
            residentKib = fakeVmRssKib,
            anonymousResidentKib = null,
            swappedKib = fakeVmSwapKib
        )
        whenever(mockProcStatmReader.readAnonymousResidentKib()) doReturn fakeStatmAnonymousResidentKib

        // When
        val result = testedReader.read()

        // Then
        checkNotNull(result)
        assertThat(result.value).isEqualTo(
            MemorySnapshot(
                footprintKib = fakeStatmAnonymousResidentKib + fakeVmSwapKib,
                nonResidentKib = fakeVmSwapKib
            )
        )
    }

    @Test
    fun `M report no non-resident memory W read() { VmSwap missing }`() {
        // Given
        whenever(mockProcStatusReader.readMemory()) doReturn ProcStatusReader.Memory(
            residentKib = fakeVmRssKib,
            anonymousResidentKib = fakeRssAnonKib,
            swappedKib = null
        )

        // When
        val result = testedReader.read()

        // Then
        checkNotNull(result)
        assertThat(result.value).isEqualTo(MemorySnapshot(footprintKib = fakeRssAnonKib, nonResidentKib = 0L))
    }

    @Test
    fun `M return null W read() { RssAnon missing, statm unavailable }`() {
        // Given
        whenever(mockProcStatusReader.readMemory()) doReturn ProcStatusReader.Memory(
            residentKib = fakeVmRssKib,
            anonymousResidentKib = null,
            swappedKib = fakeVmSwapKib
        )
        whenever(mockProcStatmReader.readAnonymousResidentKib()) doReturn null

        // When
        val result = testedReader.read()

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return statm anonymous resident with no swap W read() { status file unreadable }`() {
        // Given
        whenever(mockProcStatusReader.readMemory()) doReturn null
        whenever(mockProcStatmReader.readAnonymousResidentKib()) doReturn fakeStatmAnonymousResidentKib

        // When
        val result = testedReader.read()

        // Then
        checkNotNull(result)
        assertThat(result.value).isEqualTo(
            MemorySnapshot(footprintKib = fakeStatmAnonymousResidentKib, nonResidentKib = 0L)
        )
    }

    @Test
    fun `M read the status file once W read()`() {
        // Given
        whenever(mockProcStatusReader.readMemory()) doReturn ProcStatusReader.Memory(
            residentKib = fakeVmRssKib,
            anonymousResidentKib = fakeRssAnonKib,
            swappedKib = fakeVmSwapKib
        )

        // When
        testedReader.read()

        // Then
        verify(mockProcStatusReader).readMemory()
        verifyNoMoreInteractions(mockProcStatusReader)
    }

    private companion object {
        const val MAX_MEMORY_KIB = 16L * 1024L * 1024L
    }
}
