/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.content.res.AssetFileDescriptor
import android.content.res.AssetManager
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.io.ByteArrayInputStream
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

@Extensions(ExtendWith(MockitoExtension::class), ExtendWith(ForgeExtension::class))
@MockitoSettings(strictness = Strictness.LENIENT)
internal class ModelAssetLoaderTest {

    @Mock
    lateinit var mockAssetManager: AssetManager

    @Mock
    lateinit var mockDescriptor: AssetFileDescriptor

    @Mock
    lateinit var mockStream: FileInputStream

    @Mock
    lateinit var mockChannel: FileChannel

    @TempDir
    lateinit var temporaryDirectory: Path

    @BeforeEach
    fun `set up`() {
        whenever(mockAssetManager.openFd(MODEL_PATH)) doReturn mockDescriptor
        whenever(mockDescriptor.createInputStream()) doReturn mockStream
        whenever(mockStream.channel) doReturn mockChannel
        whenever(mockDescriptor.startOffset) doReturn MODEL_OFFSET_BYTES
        whenever(mockDescriptor.declaredLength) doReturn MODEL_LENGTH_BYTES
    }

    @Test
    fun `M map the asset range read-only and close its descriptors W loadModelBuffer()`() {
        // Given
        val modelFile = Files.write(temporaryDirectory.resolve("model"), byteArrayOf(1))
        val mappedBuffer = FileChannel.open(modelFile, StandardOpenOption.READ).use {
            it.map(FileChannel.MapMode.READ_ONLY, 0, 1)
        }
        whenever(mockChannel.map(FileChannel.MapMode.READ_ONLY, MODEL_OFFSET_BYTES, MODEL_LENGTH_BYTES))
            .thenReturn(mappedBuffer)

        // When
        val result = loadModelBuffer(mockAssetManager)

        // Then
        assertThat(result).isSameAs(mappedBuffer)
        verify(mockChannel).map(FileChannel.MapMode.READ_ONLY, MODEL_OFFSET_BYTES, MODEL_LENGTH_BYTES)
        verify(mockStream).close()
        verify(mockDescriptor).close()
        verify(mockAssetManager, never()).open(any())
    }

    @Test
    fun `M stream the asset W loadModelBuffer() {compressed asset}`(@StringForgery fakeModel: String) {
        // Given
        val bytes = fakeModel.toByteArray()
        val stream = CloseTrackingInputStream(bytes)
        whenever(mockAssetManager.openFd(MODEL_PATH)).thenThrow(FileNotFoundException())
        whenever(mockAssetManager.open(MODEL_PATH)) doReturn stream

        // When
        val result = loadModelBuffer(mockAssetManager)

        // Then
        assertThat(result).isEqualTo(ByteBuffer.wrap(bytes))
        assertThat(stream.closed).isTrue()
    }

    @Test
    fun `M close the descriptors and stream the asset W loadModelBuffer() {mapping fails}`(
        @StringForgery fakeModel: String
    ) {
        // Given
        val bytes = fakeModel.toByteArray()
        val stream = CloseTrackingInputStream(bytes)
        whenever(mockChannel.map(FileChannel.MapMode.READ_ONLY, MODEL_OFFSET_BYTES, MODEL_LENGTH_BYTES))
            .thenThrow(IOException())
        whenever(mockAssetManager.open(MODEL_PATH)) doReturn stream

        // When
        val result = loadModelBuffer(mockAssetManager)

        // Then
        assertThat(result).isEqualTo(ByteBuffer.wrap(bytes))
        assertThat(stream.closed).isTrue()
        verify(mockStream).close()
        verify(mockDescriptor).close()
    }

    @Test
    fun `M close the descriptor and stream the asset W loadModelBuffer() {stream creation fails}`(
        @StringForgery fakeModel: String
    ) {
        // Given
        val bytes = fakeModel.toByteArray()
        val stream = CloseTrackingInputStream(bytes)
        whenever(mockDescriptor.createInputStream()).thenThrow(IOException())
        whenever(mockAssetManager.open(MODEL_PATH)) doReturn stream

        // When
        val result = loadModelBuffer(mockAssetManager)

        // Then
        assertThat(result).isEqualTo(ByteBuffer.wrap(bytes))
        assertThat(stream.closed).isTrue()
        verify(mockDescriptor).close()
    }

    @Test
    fun `M propagate the read failure W loadModelBuffer() {asset missing}`() {
        // Given
        val fakeFailure = FileNotFoundException()
        whenever(mockAssetManager.openFd(MODEL_PATH)).thenThrow(FileNotFoundException())
        whenever(mockAssetManager.open(MODEL_PATH)).thenThrow(fakeFailure)

        // When
        val thrown = assertThrows<FileNotFoundException> { loadModelBuffer(mockAssetManager) }

        // Then
        assertThat(thrown).isSameAs(fakeFailure)
    }

    private class CloseTrackingInputStream(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var closed = false

        override fun close() {
            closed = true
            super.close()
        }
    }

    private companion object {
        const val MODEL_PATH = "com/datadog/android/sessionreplay/textdetection/db_text_detection.tflite"
        const val MODEL_OFFSET_BYTES = 4_096L
        const val MODEL_LENGTH_BYTES = 3_514_000L
    }
}
