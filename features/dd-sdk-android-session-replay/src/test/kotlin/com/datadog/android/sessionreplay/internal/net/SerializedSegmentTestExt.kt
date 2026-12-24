/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.net

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

internal fun SerializedRecord.toJsonString(): String {
    return String(source, startIndex, endIndex - startIndex, Charsets.UTF_8)
}

internal fun SerializedSegment.toJson(): JsonObject {
    val recordsAsJson = JsonArray()
    records.forEach { recordsAsJson.add(JsonParser.parseString(it.toJsonString())) }
    return segment.toJson().asJsonObject.apply {
        add(BatchesToSegmentsMapper.RECORDS_KEY, recordsAsJson)
    }
}
