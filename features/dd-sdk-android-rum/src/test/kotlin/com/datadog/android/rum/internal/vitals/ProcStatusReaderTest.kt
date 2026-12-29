/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.vitals

import com.datadog.android.api.InternalLogger
import com.datadog.android.rum.utils.forge.Configurator
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.quality.Strictness
import java.io.File

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class ProcStatusReaderTest {

    private lateinit var testedReader: ProcStatusReader

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @TempDir
    lateinit var fakeTempDir: File

    private lateinit var fakeStatusFile: File

    @LongForgery(min = 0L)
    var fakeVmRssKib: Long = 0L

    @LongForgery(min = 0L)
    var fakeRssAnonKib: Long = 0L

    @LongForgery(min = 0L)
    var fakeVmSwapKib: Long = 0L

    @BeforeEach
    fun `set up`(
        @StringForgery(regex = "[a-z]+(\\.[a-z]+)+") fakeProcessName: String,
        @IntForgery(min = 1, max = 256) fakeThreads: Int,
        @LongForgery(min = 0L) fakeRssFileKib: Long
    ) {
        fakeStatusFile = File(fakeTempDir, "status")
        fakeStatusFile.writeText(
            "Name:\t$fakeProcessName\n" +
                "VmRSS:\t${"$fakeVmRssKib kB".padStart(PADDED_VALUE_LENGTH)}\n" +
                "RssAnon:\t$fakeRssAnonKib kB\n" +
                "RssFile:\t$fakeRssFileKib kB\n" +
                "VmSwap:\t$fakeVmSwapKib kB\n" +
                "Threads:\t$fakeThreads\n"
        )
        testedReader = ProcStatusReader(internalLogger = mockInternalLogger, statusFile = fakeStatusFile)
    }

    @Test
    fun `M read proc self status W init()`() {
        // When
        val testedReader = ProcStatusReader(internalLogger = mockInternalLogger)

        // Then
        assertThat(testedReader.statusFile).isEqualTo(ProcStatusReader.STATUS_FILE)
    }

    @Test
    fun `M return all memory fields in kibibytes W readMemory()`() {
        // When
        val result = testedReader.readMemory()

        // Then
        assertThat(result).isEqualTo(
            ProcStatusReader.Memory(
                residentKib = fakeVmRssKib,
                anonymousResidentKib = fakeRssAnonKib,
                swappedKib = fakeVmSwapKib
            )
        )
    }

    @Test
    fun `M return null RssAnon W readMemory() { field missing }`() {
        // Given
        fakeStatusFile.writeText("VmRSS:\t$fakeVmRssKib kB\nVmSwap:\t$fakeVmSwapKib kB\n")

        // When
        val result = testedReader.readMemory()

        // Then
        assertThat(result).isEqualTo(
            ProcStatusReader.Memory(
                residentKib = fakeVmRssKib,
                anonymousResidentKib = null,
                swappedKib = fakeVmSwapKib
            )
        )
    }

    @Test
    fun `M return null VmSwap W readMemory() { unparsable value }`(
        @StringForgery(regex = "[a-z]+") fakeNotANumber: String
    ) {
        // Given
        fakeStatusFile.writeText("RssAnon:\t$fakeRssAnonKib kB\nVmSwap:\t$fakeNotANumber kB\n")

        // When
        val result = testedReader.readMemory()

        // Then
        assertThat(result).isEqualTo(
            ProcStatusReader.Memory(
                residentKib = null,
                anonymousResidentKib = fakeRssAnonKib,
                swappedKib = null
            )
        )
    }

    @Test
    fun `M return no memory fields W readMemory() { file has invalid data }`(
        @StringForgery fakeContent: String
    ) {
        // Given
        fakeStatusFile.writeText(fakeContent)

        // When
        val result = testedReader.readMemory()

        // Then
        assertThat(result).isEqualTo(
            ProcStatusReader.Memory(residentKib = null, anonymousResidentKib = null, swappedKib = null)
        )
    }

    @Test
    fun `M not match a field by prefix W readMemory()`() {
        // Given
        fakeStatusFile.writeText("VmRSSExtra:\t$fakeVmRssKib kB\n")

        // When
        val result = testedReader.readMemory()

        // Then
        assertThat(result?.residentKib).isNull()
    }

    @Test
    fun `M return null W readMemory() { file doesn't exist }`() {
        // Given
        fakeStatusFile.delete()

        // When
        val result = testedReader.readMemory()

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return null W readMemory() { file isn't readable }`() {
        // Given
        val mockFile = mock<File> {
            on { exists() } doReturn true
            on { canRead() } doReturn false
        }

        // When
        val result = ProcStatusReader(mockInternalLogger, mockFile).readMemory()

        // Then
        assertThat(result).isNull()
    }

    private companion object {
        const val PADDED_VALUE_LENGTH = 11
    }
}
