/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.vitals

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.datadog.android.api.InternalLogger
import com.datadog.android.rum.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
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
import org.mockito.Mockito
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.io.File

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class ProcStatmReaderTest {

    private lateinit var testedReader: ProcStatmReader

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @TempDir
    lateinit var fakeTempDir: File

    private lateinit var fakeStatmFile: File

    private var fakePageSizeBytes: Long = 0L

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeStatmFile = File(fakeTempDir, "statm")
        fakePageSizeBytes = forge.anElementFrom(PAGE_SIZE_4_KIB, PAGE_SIZE_16_KIB)
        testedReader = ProcStatmReader(
            internalLogger = mockInternalLogger,
            statmFile = fakeStatmFile,
            pageSizeBytesProvider = { fakePageSizeBytes }
        )
    }

    @Test
    fun `M read proc self statm W init()`() {
        // When
        val testedReader = ProcStatmReader(internalLogger = mockInternalLogger)

        // Then
        assertThat(testedReader.statmFile).isEqualTo(ProcStatmReader.STATM_FILE)
    }

    @Test
    fun `M return resident minus shared in kibibytes W readAnonymousResidentKib()`(
        @LongForgery(min = 0L, max = MAX_PAGES) fakeSharedPages: Long,
        @LongForgery(min = 0L, max = MAX_PAGES) fakeAnonymousPages: Long,
        @LongForgery(min = 0L, max = MAX_PAGES) fakeSizePages: Long,
        @LongForgery(min = 0L, max = MAX_PAGES) fakeTextPages: Long,
        @LongForgery(min = 0L, max = MAX_PAGES) fakeDataPages: Long
    ) {
        // Given
        val fakeResidentPages = fakeSharedPages + fakeAnonymousPages
        fakeStatmFile.writeText(
            "$fakeSizePages $fakeResidentPages $fakeSharedPages $fakeTextPages 0 $fakeDataPages 0\n"
        )

        // When
        val result = testedReader.readAnonymousResidentKib()

        // Then
        assertThat(result).isEqualTo(fakeAnonymousPages * fakePageSizeBytes / BYTES_IN_KIB)
    }

    @Test
    fun `M return null W readAnonymousResidentKib() { shared above resident }`(
        @LongForgery(min = 0L, max = MAX_PAGES) fakeResidentPages: Long,
        @LongForgery(min = 1L, max = MAX_PAGES) fakeExtraSharedPages: Long
    ) {
        // Given
        fakeStatmFile.writeText("0 $fakeResidentPages ${fakeResidentPages + fakeExtraSharedPages} 0 0 0 0\n")

        // When
        val result = testedReader.readAnonymousResidentKib()

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return null W readAnonymousResidentKib() { unparsable shared }`(
        @LongForgery(min = 0L, max = MAX_PAGES) fakeResidentPages: Long,
        @StringForgery(regex = "[a-z]+") fakeNotANumber: String
    ) {
        // Given
        fakeStatmFile.writeText("0 $fakeResidentPages $fakeNotANumber 0 0 0 0\n")

        // When
        val result = testedReader.readAnonymousResidentKib()

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return null W readAnonymousResidentKib() { missing shared }`(
        @LongForgery(min = 0L, max = MAX_PAGES) fakeResidentPages: Long
    ) {
        // Given
        fakeStatmFile.writeText("0 $fakeResidentPages\n")

        // When
        val result = testedReader.readAnonymousResidentKib()

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return null W readAnonymousResidentKib() { unknown page size }`(
        @LongForgery(min = 0L, max = MAX_PAGES) fakeResidentPages: Long,
        @LongForgery(max = 1L) fakeInvalidPageSizeBytes: Long
    ) {
        // Given
        fakeStatmFile.writeText("0 $fakeResidentPages 0 0 0 0 0\n")
        val testedReader = ProcStatmReader(
            internalLogger = mockInternalLogger,
            statmFile = fakeStatmFile,
            pageSizeBytesProvider = { fakeInvalidPageSizeBytes }
        )

        // When
        val result = testedReader.readAnonymousResidentKib()

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M use the system page size W readAnonymousResidentKib() { default page size provider }`(
        @LongForgery(min = 0L, max = MAX_PAGES) fakeAnonymousPages: Long
    ) {
        // Given
        fakeStatmFile.writeText("0 $fakeAnonymousPages 0 0 0 0 0\n")
        val testedReader = ProcStatmReader(internalLogger = mockInternalLogger, statmFile = fakeStatmFile)

        Mockito.mockStatic(Os::class.java).use {
            whenever(Os.sysconf(OsConstants._SC_PAGESIZE)) doReturn fakePageSizeBytes

            // When
            val result = testedReader.readAnonymousResidentKib()

            // Then
            assertThat(result).isEqualTo(fakeAnonymousPages * fakePageSizeBytes / BYTES_IN_KIB)
        }
    }

    @Test
    fun `M return null and log W readAnonymousResidentKib() { page size can't be read }`(
        @LongForgery(min = 0L, max = MAX_PAGES) fakeResidentPages: Long
    ) {
        // Given
        fakeStatmFile.writeText("0 $fakeResidentPages 0 0 0 0 0\n")
        val testedReader = ProcStatmReader(internalLogger = mockInternalLogger, statmFile = fakeStatmFile)
        val fakeError = ErrnoException("sysconf", OsConstants.EINVAL)

        Mockito.mockStatic(Os::class.java).use {
            whenever(Os.sysconf(OsConstants._SC_PAGESIZE)) doAnswer { throw fakeError }

            // When
            val result = testedReader.readAnonymousResidentKib()

            // Then
            assertThat(result).isNull()
            mockInternalLogger.verifyLog(
                level = InternalLogger.Level.ERROR,
                targets = listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
                message = "Unable to read the memory page size",
                throwable = fakeError
            )
        }
    }

    @Test
    fun `M return null W readAnonymousResidentKib() { file doesn't exist }`() {
        // When
        val result = testedReader.readAnonymousResidentKib()

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return null W readAnonymousResidentKib() { file isn't readable }`() {
        // Given
        val mockFile = mock<File> {
            on { exists() } doReturn true
            on { canRead() } doReturn false
        }

        // When
        val result = ProcStatmReader(mockInternalLogger, mockFile) { fakePageSizeBytes }.readAnonymousResidentKib()

        // Then
        assertThat(result).isNull()
    }

    private companion object {
        const val PAGE_SIZE_4_KIB = 4096L
        const val PAGE_SIZE_16_KIB = 16384L
        const val BYTES_IN_KIB = 1024L
        const val MAX_PAGES = 4L * 1024L * 1024L
    }
}
