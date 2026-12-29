/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.cronet.internal

import org.chromium.net.UrlRequest
import java.nio.ByteBuffer

/** Given to the application instead of the Cronet request, to know where each read starts in the buffer. */
internal class CronetBodyCapturingRequestWrapper(
    override val delegate: UrlRequest,
    internal val responseBody: CronetResponseBodyCapture
) : CronetUrlRequestWrapper() {

    override fun read(buffer: ByteBuffer) {
        responseBody.onRead(buffer)
        super.read(buffer)
    }
}
