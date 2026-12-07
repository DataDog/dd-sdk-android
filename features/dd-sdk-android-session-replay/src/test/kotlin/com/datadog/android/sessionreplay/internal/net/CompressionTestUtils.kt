/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.net

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

private const val INFLATE_BUFFER_SIZE_IN_BYTES = 8192

internal fun inflateCompressedBytes(compressed: ByteArray): ByteArray {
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
