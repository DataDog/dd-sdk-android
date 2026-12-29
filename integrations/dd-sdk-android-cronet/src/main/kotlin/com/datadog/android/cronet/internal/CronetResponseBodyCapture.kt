/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.cronet.internal

import com.datadog.android.api.instrumentation.network.HttpBodySnapshot
import java.io.ByteArrayOutputStream
import java.nio.Buffer
import java.nio.ByteBuffer

/**
 * Keeps a copy of the beginning of a response body while the application reads it.
 *
 * Cronet writes the received bytes from the position the buffer had when it was passed to
 * [org.chromium.net.UrlRequest.read], and moves the position to their end. The application may read
 * into a buffer it has not cleared, so the initial position has to be recorded at each read.
 *
 * The body is written on the executor of the request callback, and read on the one of the
 * request-finished listener.
 *
 * @param reportError called at most once, when the body can't be captured.
 */
internal class CronetResponseBodyCapture(
    private val reportError: (() -> String) -> Unit
) {
    // null when some part of the body is missing, or when the body is not needed anymore
    private var capturedBytes: ByteArrayOutputStream? = ByteArrayOutputStream()
    private var readStart: Int? = null
    private var isTruncated = false

    /** Must be called before the read is requested: from then on, Cronet owns the buffer. */
    @Synchronized
    fun onRead(buffer: ByteBuffer) {
        readStart = buffer.position()
    }

    /** Must be called before the application gets the buffer back. The buffer is not modified. */
    @Synchronized
    fun onReadCompleted(buffer: ByteBuffer?) {
        val output = capturedBytes
        if (output == null || isTruncated) return
        val start = readStart
        readStart = null

        if (buffer == null || start == null || start > buffer.position()) {
            capturedBytes = null
            reportError { ERROR_INCONSISTENT_READ }
        } else {
            output.append(buffer, start)
        }
    }

    /**
     * Returns the captured body, or null if some part of it is missing.
     * @param maxBytes the maximum number of bytes to return
     * @param contentType the content type of the response
     */
    @Synchronized
    fun snapshot(maxBytes: Long, contentType: String?): HttpBodySnapshot? {
        val bytes = capturedBytes?.toByteArray()
        return when {
            bytes == null || maxBytes <= 0 -> null
            bytes.size > maxBytes -> {
                @Suppress("UnsafeThirdPartyFunctionCall") // maxBytes is positive
                HttpBodySnapshot(bytes.copyOf(maxBytes.toInt()), contentType, isTruncated = true)
            }
            else -> HttpBodySnapshot(bytes, contentType, isTruncated)
        }
    }

    /**
     * Drops the captured body. Must be called once it is not needed: the application may keep the request
     * it got in its callback, and this object with it.
     */
    @Synchronized
    fun release() {
        capturedBytes = null
    }

    private fun ByteArrayOutputStream.append(buffer: ByteBuffer, start: Int) {
        val receivedCount = buffer.position() - start
        val keptCount = receivedCount.coerceAtMost(MAX_BODY_BYTES - size())
        isTruncated = keptCount < receivedCount

        val source = buffer.duplicate()
        val chunk = ByteArray(keptCount)
        // ByteBuffer.position(int) doesn't exist before API 28, only the one of Buffer does
        @Suppress("UnsafeThirdPartyFunctionCall", "USELESS_CAST") // start is within the limit of the buffer
        (source as Buffer).position(start)
        @Suppress("UnsafeThirdPartyFunctionCall") // the kept bytes are before the limit of the buffer
        source.get(chunk)
        @Suppress("UnsafeThirdPartyFunctionCall") // the whole array is written
        write(chunk, 0, chunk.size)
    }

    internal companion object {
        internal const val ERROR_INCONSISTENT_READ =
            "The response body can't be captured: the position of the read buffer is unknown or inconsistent."

        private const val MAX_BODY_BYTES = HttpBodySnapshot.DEFAULT_MAX_BODY_BYTES.toInt()
    }
}
