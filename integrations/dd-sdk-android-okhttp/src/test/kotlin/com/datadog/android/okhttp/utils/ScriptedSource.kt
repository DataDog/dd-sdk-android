/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.utils

import okio.Buffer
import okio.Source
import okio.Timeout
import java.io.IOException

/**
 * Returns one chunk per read, like a network source returning what has arrived so far,
 * then fails with [failWith] or reaches the end of the body.
 */
internal class ScriptedSource(
    chunks: List<String>,
    private val failWith: IOException? = null,
    private val beforeEachRead: (index: Int) -> Unit = {}
) : Source {
    private val remaining = ArrayDeque(chunks)

    var readCount = 0
        private set

    override fun read(sink: Buffer, byteCount: Long): Long {
        if (remaining.isNotEmpty()) beforeEachRead(readCount)
        val chunk = remaining.removeFirstOrNull() ?: failWith?.let { throw it } ?: return -1L
        readCount++
        sink.writeUtf8(chunk)
        return chunk.length.toLong()
    }

    override fun timeout(): Timeout = Timeout.NONE

    override fun close() = Unit
}
