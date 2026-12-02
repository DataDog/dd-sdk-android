/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.internal.llm

import com.datadog.android.internal.time.TimeProvider
import okhttp3.MediaType
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.Source
import okio.buffer
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** What [LlmResponseBody] saw once the app finished reading the body. */
internal class LlmBodyEnd(
    /** The body bytes, or `null` if the body was larger than the capture limit. */
    val body: ByteArray?,
    val chunkTiming: LlmChunkTiming,
    /** The error that ended the read, if any. */
    val error: IOException?
)

/**
 * Wraps an LLM response body to see its bytes as the app reads them, without reading ahead or holding them back.
 *
 * Each non-empty read is a chunk: its time is recorded and its bytes are copied, up to [maxCapturedBytes]
 * (past the limit the copy is dropped, like on iOS). [onEnd] is called once, on the thread that reads or closes
 * the body, when the body is exhausted, closed or fails.
 */
internal class LlmResponseBody(
    private val delegate: ResponseBody,
    private val timeProvider: TimeProvider,
    private val maxCapturedBytes: Long = MAX_CAPTURED_BYTES,
    private val onEnd: (LlmBodyEnd) -> Unit
) : ResponseBody() {

    private val chunkTiming = LlmChunkTiming()
    private var captured: Buffer? = Buffer()
    private val hasEnded = AtomicBoolean(false)

    private val recordingSource: BufferedSource by lazy {
        @Suppress("UnsafeThirdPartyFunctionCall") // the source is not null
        RecordingSource(delegate.source()).buffer()
    }

    override fun contentType(): MediaType? = delegate.contentType()

    override fun contentLength(): Long = delegate.contentLength()

    override fun source(): BufferedSource = recordingSource

    private fun end(error: IOException?) {
        if (hasEnded.compareAndSet(false, true)) {
            @Suppress("UnsafeThirdPartyFunctionCall") // reads the whole buffer, so no EOFException
            onEnd(LlmBodyEnd(captured?.readByteArray(), chunkTiming, error))
        }
    }

    private inner class RecordingSource(delegate: Source) : ForwardingSource(delegate) {

        override fun read(sink: Buffer, byteCount: Long): Long {
            val bytesRead = try {
                @Suppress("UnsafeThirdPartyFunctionCall") // read() allows throwing IOException
                super.read(sink, byteCount)
            } catch (e: IOException) {
                end(e)
                @Suppress("ThrowingInternalException") // the app gets the error it would get without the SDK
                throw e
            }
            if (bytesRead == -1L) {
                end(null)
            } else if (bytesRead > 0L) {
                chunkTiming.register(timeProvider.getDeviceElapsedTimeNanos())
                capture(sink, bytesRead)
            }
            return bytesRead
        }

        override fun close() {
            try {
                @Suppress("UnsafeThirdPartyFunctionCall") // close() allows throwing IOException
                super.close()
            } finally {
                end(null)
            }
        }

        private fun capture(sink: Buffer, bytesRead: Long) {
            val buffer = captured ?: return
            if (buffer.size + bytesRead > maxCapturedBytes) {
                @Suppress("UnsafeThirdPartyFunctionCall") // clearing an in-memory buffer doesn't throw
                buffer.clear()
                captured = null
            } else {
                // The new bytes are at the end of the sink.
                @Suppress("UnsafeThirdPartyFunctionCall") // the range is within the sink
                sink.copyTo(buffer, sink.size - bytesRead, bytesRead)
            }
        }
    }

    internal companion object {
        /** Same limit as the iOS SDK for bodies delivered in chunks. */
        internal const val MAX_CAPTURED_BYTES: Long = 512L * 1024L
    }
}
