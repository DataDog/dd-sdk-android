/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.internal.llm

import com.datadog.android.internal.time.TimeProvider
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import java.io.IOException

internal class LlmResponseBodyTest {

    private val fakeChunks = listOf("data: {\"a\":1}\n\n", "data: {\"b\":2}\n\n", "data: [DONE]\n\n")

    private val ends = mutableListOf<LlmBodyEnd>()

    private var fakeNowNs = 0L

    @Test
    fun `M pass each chunk to the app as it is read and record its time W read()`() {
        // Given
        val scriptedSource = ScriptedSource(fakeChunks)
        val testedBody = llmResponseBody(scriptedSource)
        val appSource = testedBody.source()
        val appReads = mutableListOf<String>()

        // When
        fakeChunks.indices.forEach { index ->
            fakeNowNs = (index + 1) * 100L
            val buffer = Buffer()
            appSource.read(buffer, 8_192L)
            appReads += buffer.readUtf8()
            assertThat(scriptedSource.readCount).isEqualTo(index + 1)
        }
        val eof = appSource.read(Buffer(), 8_192L)

        // Then
        assertThat(appReads).isEqualTo(fakeChunks)
        assertThat(eof).isEqualTo(-1L)
        val end = ends.single()
        assertThat(end.body?.toString(Charsets.UTF_8)).isEqualTo(fakeChunks.joinToString(""))
        assertThat(end.error).isNull()
        assertThat(end.chunkTiming.firstChunkTimeNs).isEqualTo(100L)
        assertThat(end.chunkTiming.lastChunkTimeNs).isEqualTo(300L)
    }

    @Test
    fun `M end once with what was read W close() {before the end of the body}`() {
        // Given
        val testedBody = llmResponseBody(ScriptedSource(fakeChunks))
        testedBody.source().read(Buffer(), 8_192L)

        // When
        testedBody.close()
        testedBody.close()

        // Then
        assertThat(ends.single().body?.toString(Charsets.UTF_8)).isEqualTo(fakeChunks.first())
    }

    @Test
    fun `M end with the error and rethrow it W read() {read fails}`() {
        // Given
        val fakeError = IOException("connection reset")
        val testedBody = llmResponseBody(ScriptedSource(fakeChunks.take(1), failWith = fakeError))
        val appSource = testedBody.source()
        appSource.read(Buffer(), 8_192L)

        // When
        val thrown = assertThrows<IOException> { appSource.read(Buffer(), 8_192L) }

        // Then
        assertThat(thrown).isSameAs(fakeError)
        assertThat(ends.single().error).isSameAs(fakeError)
    }

    @Test
    fun `M drop the body but keep passing it to the app W read() {body over the capture limit}`() {
        // Given
        val testedBody = llmResponseBody(ScriptedSource(fakeChunks), maxCapturedBytes = 20L)

        // When
        val appBody = testedBody.source().readUtf8()

        // Then
        assertThat(appBody).isEqualTo(fakeChunks.joinToString(""))
        val end = ends.single()
        assertThat(end.body).isNull()
        assertThat(end.chunkTiming.lastChunkTimeNs).isNotNull()
    }

    private fun llmResponseBody(
        source: Source,
        maxCapturedBytes: Long = LlmResponseBody.MAX_CAPTURED_BYTES
    ) = LlmResponseBody(
        delegate = source.buffer().asResponseBody("text/event-stream".toMediaType()),
        timeProvider = mock<TimeProvider> { on { getDeviceElapsedTimeNanos() } doAnswer { fakeNowNs } },
        maxCapturedBytes = maxCapturedBytes,
        onEnd = { ends += it }
    )

    /** Returns one chunk per read, like a network source returning what has arrived so far. */
    private class ScriptedSource(
        chunks: List<String>,
        private val failWith: IOException? = null
    ) : Source {
        private val remaining = ArrayDeque(chunks)
        var readCount = 0
            private set

        override fun read(sink: Buffer, byteCount: Long): Long {
            val chunk = remaining.removeFirstOrNull() ?: failWith?.let { throw it } ?: return -1L
            readCount++
            sink.writeUtf8(chunk)
            return chunk.length.toLong()
        }

        override fun timeout(): Timeout = Timeout.NONE

        override fun close() = Unit
    }
}
