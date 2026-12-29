/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.net

import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.processor.EnrichedRecord
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.zip.Inflater
import kotlin.math.min

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class BytesCompressorTest {

    lateinit var testedBytesCompressor: BytesCompressor

    @BeforeEach
    fun `set up`() {
        testedBytesCompressor = BytesCompressor()
    }

    @RepeatedTest(20)
    fun `M compress the provided bytearray W compressBytes`(
        @Forgery fakeEnrichedRecord: EnrichedRecord
    ) {
        // Given
        val fakeData = fakeEnrichedRecord.toJson()
        val fakeDataAsByteArray = fakeData.toByteArray()

        // When
        val compressed = testedBytesCompressor.compressBytes(fakeDataAsByteArray)

        // Then
        // Decompress the bytes by removing the last fake checksum
        val decompressor = Inflater()
        decompressor.setInput(
            compressed.sliceArray(
                0..compressed.size -
                    BytesCompressor.CHECKSUM_FLAG_SIZE_IN_BYTES
            )
        )
        val result = ByteArray(fakeDataAsByteArray.size)
        val resultLength = decompressor.inflate(result)
        decompressor.end()
        val outputString = String(result, 0, resultLength)
        assertThat(fakeData).isEqualTo(outputString)
    }

    @Test
    fun `M restore the original data W compressBytes() {incompressible data}`(
        @LongForgery fakeSeed: Long,
        @IntForgery(min = 0, max = 262_144) fakeSize: Int
    ) {
        // Given
        val fakeData = ByteArray(fakeSize).also { Random(fakeSeed).nextBytes(it) }

        // When
        val compressed = testedBytesCompressor.compressBytes(fakeData)

        // Then
        assertThat(inflate(compressed)).isEqualTo(fakeData)
    }

    @RepeatedTest(10)
    fun `M compress streamed chunks and return raw size W compressStream()`(
        @Forgery fakeEnrichedRecord: EnrichedRecord,
        forge: Forge
    ) {
        // Given
        val fakeData = fakeEnrichedRecord.toJson()
        val fakeDataAsByteArray = fakeData.toByteArray()
        val chunkSize = forge.anInt(min = 1, max = 1024)

        // When
        val compressed = testedBytesCompressor.compressStream { outputStream ->
            var offset = 0
            while (offset < fakeDataAsByteArray.size) {
                if (offset == 0) {
                    outputStream.write(fakeDataAsByteArray[0].toInt() and 0xFF)
                    offset += 1
                } else {
                    val length = min(chunkSize, fakeDataAsByteArray.size - offset)
                    outputStream.write(fakeDataAsByteArray, offset, length)
                    offset += length
                }
            }
        }

        // Then
        assertThat(compressed.rawSize).isEqualTo(fakeDataAsByteArray.size)
        assertThat(inflate(compressed.data)).isEqualTo(fakeDataAsByteArray)
        val decompressor = Inflater()
        try {
            decompressor.setInput(
                compressed.data.sliceArray(
                    0..compressed.data.size - BytesCompressor.CHECKSUM_FLAG_SIZE_IN_BYTES
                )
            )
            val result = ByteArray(fakeDataAsByteArray.size)
            val resultLength = decompressor.inflate(result)
            assertThat(String(result, 0, resultLength)).isEqualTo(fakeData)
        } finally {
            decompressor.end()
        }
    }

    @Test
    fun `M restore the original data W compressStream() {incompressible multi-chunk data}`(
        @LongForgery fakeSeed: Long,
        @IntForgery(min = 16_385, max = 262_144) fakeSize: Int,
        @IntForgery(min = 128, max = 8192) fakeChunkSize: Int
    ) {
        // Given
        val fakeData = ByteArray(fakeSize).also { Random(fakeSeed).nextBytes(it) }

        // When
        val compressed = testedBytesCompressor.compressStream { outputStream ->
            var offset = 0
            while (offset < fakeData.size) {
                val length = min(fakeChunkSize, fakeData.size - offset)
                outputStream.write(fakeData, offset, length)
                offset += length
            }
        }

        // Then
        assertThat(compressed.rawSize).isEqualTo(fakeData.size)
        assertThat(inflate(compressed.data)).isEqualTo(fakeData)
    }

    @Test
    fun `M return valid empty stream W compressStream() {empty input}`() {
        // When
        val compressed = testedBytesCompressor.compressStream { }

        // Then
        assertThat(compressed.rawSize).isEqualTo(0)
        assertThat(inflate(compressed.data)).isEmpty()
    }

    private fun inflate(compressed: ByteArray): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(compressed)
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(INFLATE_BUFFER_SIZE_IN_BYTES)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                check(count > 0 || inflater.finished()) { "The compressed stream is truncated or invalid" }
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        } finally {
            inflater.end()
        }
    }

    companion object {
        private const val INFLATE_BUFFER_SIZE_IN_BYTES = 8192
    }
}
