/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.net

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.zip.Deflater

/**
 *  Compresses the payload data using the ZIP compression algorithm.
 *  This class is meant for internal usage.
 */
internal class BytesCompressor {

    fun compressBytes(uncompressedData: ByteArray): ByteArray {
        return compressStream { outputStream ->
            @Suppress("UnsafeThirdPartyFunctionCall")
            // DeflatingCountingOutputStream.write does not throw IOException
            outputStream.write(uncompressedData)
        }.data
    }

    fun compressStream(writeInput: (OutputStream) -> Unit): CompressedData {
        // Create the compressor with the configured compression level.
        val deflater = Deflater(COMPRESSION_LEVEL)
        val outputStream = ByteArrayOutputStream(INITIAL_OUTPUT_BUFFER_SIZE_BYTES)
        val chunkBuffer = ByteArray(CHUNK_SIZE_BYTES)
        val deflatingStream = DeflatingCountingOutputStream(deflater, outputStream, chunkBuffer)

        try {
            writeInput(deflatingStream)

            // In order to align with dogweb's way of decompressing segments we need to flush
            // using the SYNC_FLUSH flag which appends the 0000FFFF sync marker.
            var bytesRead: Int
            do {
                @Suppress("UnsafeThirdPartyFunctionCall")
                // we are only calling this with valid buffer bounds and flush flag
                bytesRead = deflater.deflate(chunkBuffer, 0, chunkBuffer.size, Deflater.SYNC_FLUSH)
                if (bytesRead > 0) {
                    @Suppress("UnsafeThirdPartyFunctionCall")
                    // bytesRead is bounded by chunkBuffer.size
                    outputStream.write(chunkBuffer, 0, bytesRead)
                }
            } while (bytesRead == chunkBuffer.size)

            // In order to align with dogweb's way of decompressing segments we need to finish
            // the stream to append the final block and checksum trailer.
            deflater.finish()
            while (!deflater.finished()) {
                // we are only calling this with valid buffer bounds and flush flag
                @Suppress("UnsafeThirdPartyFunctionCall")
                val trailerBytesRead = deflater.deflate(chunkBuffer, 0, chunkBuffer.size, Deflater.FULL_FLUSH)
                if (trailerBytesRead > 0) {
                    @Suppress("UnsafeThirdPartyFunctionCall")
                    // trailerBytesRead is bounded by chunkBuffer.size
                    outputStream.write(chunkBuffer, 0, trailerBytesRead)
                } else {
                    break
                }
            }
        } finally {
            deflater.end()
        }

        return CompressedData(
            data = outputStream.toByteArray(),
            rawSize = deflatingStream.rawSize
        )
    }

    internal class CompressedData(
        val data: ByteArray,
        val rawSize: Int
    )

    private class DeflatingCountingOutputStream(
        private val deflater: Deflater,
        private val output: ByteArrayOutputStream,
        private val chunkBuffer: ByteArray
    ) : OutputStream() {

        var rawSize: Int = 0
            private set

        private val singleByteBuffer = ByteArray(1)

        override fun write(b: Int) {
            singleByteBuffer[0] = b.toByte()
            write(singleByteBuffer, 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (off < 0 || len <= 0 || len > b.size - off) {
                return
            }
            rawSize += len
            @Suppress("UnsafeThirdPartyFunctionCall")
            // bounds validated above
            deflater.setInput(b, off, len)
            while (!deflater.needsInput()) {
                // we are only calling this with valid buffer bounds and flush flag
                @Suppress("UnsafeThirdPartyFunctionCall")
                val bytesRead = deflater.deflate(chunkBuffer, 0, chunkBuffer.size, Deflater.NO_FLUSH)
                if (bytesRead > 0) {
                    @Suppress("UnsafeThirdPartyFunctionCall")
                    // bytesRead is bounded by chunkBuffer.size
                    output.write(chunkBuffer, 0, bytesRead)
                } else {
                    break
                }
            }
        }
    }

    companion object {
        internal const val CHECKSUM_FLAG_SIZE_IN_BYTES = 6

        private const val CHUNK_SIZE_BYTES = 16 * 1024
        private const val INITIAL_OUTPUT_BUFFER_SIZE_BYTES = 8 * 1024

        // We are using compression level 6 in order to align with the same compression type used
        // in the browser sdk.
        private const val COMPRESSION_LEVEL = 6
    }
}
