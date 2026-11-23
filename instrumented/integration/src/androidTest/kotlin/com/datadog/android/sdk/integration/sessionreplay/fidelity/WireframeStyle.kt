/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import android.graphics.Color
import android.util.Base64
import com.google.gson.JsonObject

private const val RGB_LENGTH = 6
private const val RGBA_LENGTH = 8

/**
 * `#RRGGBB` or `#RRGGBBAA`, which is how wireframes encode colors, as an ARGB color, or null when
 * there is none.
 */
internal fun parseColor(hex: String?): Int? {
    val raw = hex?.removePrefix("#") ?: return null
    return when (raw.length) {
        RGB_LENGTH -> Color.parseColor("#$raw")
        RGBA_LENGTH -> Color.parseColor("#${raw.substring(RGB_LENGTH)}${raw.substring(0, RGB_LENGTH)}")
        else -> null
    }
}

/**
 * The bytes of the picture an image wireframe shows: what it carries itself, or else the resource
 * it names in [resources]. Null when it has neither.
 */
internal fun JsonObject.imageBytes(resources: Map<String, ByteArray>): ByteArray? {
    return get("base64")?.asString?.let { Base64.decode(it, Base64.DEFAULT) }
        ?: get("resourceId")?.asString?.let { resources[it] }
}
