/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import com.datadog.android.sdk.rules.HandledRequest
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartReader

private const val RESOURCE_PART_NAME = "image"
private val FILENAME_REGEX = Regex("filename=\"([^\"]*)\"")

/**
 * Extracts the Session Replay resources (image bytes keyed by resource identifier) carried by a
 * handled request. Requests without resources, such as segment uploads, yield an empty map.
 */
internal fun HandledRequest.extractSrResources(): Map<String, ByteArray> {
    val boundary = headers?.get("Content-Type")?.toMediaTypeOrNull()?.parameter("boundary")
        ?: return emptyMap()
    val resources = mutableMapOf<String, ByteArray>()
    MultipartReader(requestBuffer.clone(), boundary).use { reader ->
        while (true) {
            val part = reader.nextPart() ?: break
            val disposition = part.headers["Content-Disposition"].orEmpty()
            val filename = FILENAME_REGEX.find(disposition)?.groupValues?.get(1)
            val bytes = part.body.readByteArray()
            if (disposition.contains("name=\"$RESOURCE_PART_NAME\"") && filename != null) {
                resources[filename] = bytes
            }
        }
    }
    return resources
}
