/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.webview.internal.profiling

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

internal class WebViewTraceCompressor {

    fun compress(uncompressedData: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        val outputStream = ByteArrayOutputStream(INITIAL_OUTPUT_BUFFER_SIZE_BYTES)
        val chunkBuffer = ByteArray(CHUNK_SIZE_BYTES)
        try {
            @Suppress("UnsafeThirdPartyFunctionCall")
            // Valid input array
            deflater.setInput(uncompressedData)
            deflater.finish()
            while (!deflater.finished()) {
                // Valid buffer bounds and flush mode
                @Suppress("UnsafeThirdPartyFunctionCall")
                val bytesRead = deflater.deflate(chunkBuffer, 0, chunkBuffer.size, Deflater.NO_FLUSH)
                if (bytesRead > 0) {
                    @Suppress("UnsafeThirdPartyFunctionCall")
                    // bytesRead is bounded by chunkBuffer.size
                    outputStream.write(chunkBuffer, 0, bytesRead)
                } else {
                    break
                }
            }
        } finally {
            deflater.end()
        }
        return outputStream.toByteArray()
    }

    companion object {
        private const val CHUNK_SIZE_BYTES = 16 * 1024
        private const val INITIAL_OUTPUT_BUFFER_SIZE_BYTES = 8 * 1024
    }
}
