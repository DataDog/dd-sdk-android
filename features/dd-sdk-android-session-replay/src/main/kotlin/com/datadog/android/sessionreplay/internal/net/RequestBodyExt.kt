/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.net

import okhttp3.MediaType
import okhttp3.RequestBody
import okio.Buffer
import okio.BufferedSink
import okio.buffer
import okio.sink
import java.io.IOException
import java.io.OutputStream

/**
 * Serializes the body into a single [ByteArray]. When the content length is known, the body is
 * written directly into a pre-sized array, avoiding an intermediate full-size [Buffer] copy.
 * Callers must handle the [IOException].
 */
@Throws(IOException::class)
internal fun RequestBody.toByteArray(): ByteArray {
    val contentLength = contentLength()
    if (contentLength !in 0L..Int.MAX_VALUE.toLong()) {
        val buffer = Buffer()
        @Suppress("UnsafeThirdPartyFunctionCall") // propagated to the caller
        writeTo(buffer)
        @Suppress("UnsafeThirdPartyFunctionCall") // propagated to the caller
        return buffer.readByteArray()
    }
    val stream = FixedSizeOutputStream(contentLength.toInt())
    @Suppress("UnsafeThirdPartyFunctionCall") // propagated to the caller
    stream.sink().buffer().use { writeTo(it) }
    return stream.toByteArray()
}

/**
 * Creates a [RequestBody] that writes this array to the sink in segment-sized pieces. The body
 * itself is unchanged (same bytes, known content length); only the writes are bounded. A single
 * bulk write of a large array would be copied whole into the [BufferedSink]'s internal buffer
 * before being emitted; bounded writes keep that buffer to about one segment.
 */
internal fun ByteArray.toRequestBodyWithBoundedWrites(contentType: MediaType?): RequestBody {
    return BoundedWriteByteArrayRequestBody(this, contentType)
}

private class BoundedWriteByteArrayRequestBody(
    private val content: ByteArray,
    private val contentType: MediaType?
) : RequestBody() {

    override fun contentType(): MediaType? = contentType

    override fun contentLength(): Long = content.size.toLong()

    override fun writeTo(sink: BufferedSink) {
        var offset = 0
        while (offset < content.size) {
            val byteCount = minOf(MAX_WRITE_SIZE_BYTES, content.size - offset)
            @Suppress("UnsafeThirdPartyFunctionCall") // propagated to the caller
            sink.write(content, offset, byteCount)
            offset += byteCount
        }
    }

    private companion object {
        // Okio segment size
        const val MAX_WRITE_SIZE_BYTES = 8 * 1024
    }
}

private class FixedSizeOutputStream(size: Int) : OutputStream() {
    private val target = ByteArray(size)
    private var position = 0

    override fun write(b: Int) {
        @Suppress("ThrowingInternalException") // OutputStream contract
        if (position >= target.size) throw IOException(OVERFLOW_ERROR)
        target[position++] = b.toByte()
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        @Suppress("ThrowingInternalException") // OutputStream contract
        if (len > target.size - position) throw IOException(OVERFLOW_ERROR)
        @Suppress("UnsafeThirdPartyFunctionCall") // bounds checked above, same element type
        System.arraycopy(b, off, target, position, len)
        position += len
    }

    fun toByteArray(): ByteArray {
        @Suppress("ThrowingInternalException") // propagated to the caller
        if (position != target.size) throw IOException(UNDERFLOW_ERROR)
        return target
    }

    private companion object {
        const val OVERFLOW_ERROR = "Request body is larger than its declared content length"
        const val UNDERFLOW_ERROR = "Request body is smaller than its declared content length"
    }
}
