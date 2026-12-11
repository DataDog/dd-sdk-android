/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import android.graphics.RectF
import com.google.gson.JsonObject

/**
 * The bounds of a wireframe in screen pixels, which is what the wireframe's density independent
 * bounds come to on a screen of [density].
 */
internal fun JsonObject.boundsPx(density: Float): RectF {
    val left = get("x").asFloat * density
    val top = get("y").asFloat * density
    return RectF(left, top, left + get("width").asFloat * density, top + get("height").asFloat * density)
}

/**
 * What a wireframe shows once its clip is taken off its bounds, in screen pixels.
 */
internal fun JsonObject.visibleBoundsPx(density: Float): RectF {
    val bounds = boundsPx(density)
    val clip = getAsJsonObject("clip") ?: return bounds
    fun clipped(side: String) = (clip.get(side)?.asFloat ?: 0f) * density
    return RectF(
        bounds.left + clipped("left"),
        bounds.top + clipped("top"),
        bounds.right - clipped("right"),
        bounds.bottom - clipped("bottom")
    )
}

/**
 * @return how much two rectangles overlap, from 0 (they do not) to 1 (they are the same)
 */
internal fun overlapRatio(first: RectF, second: RectF): Float {
    val intersection = RectF(second)
    if (first.isEmpty || second.isEmpty || !intersection.intersect(first)) {
        return 0f
    }
    val intersectionArea = intersection.width() * intersection.height()
    val unionArea = first.width() * first.height() + second.width() * second.height() - intersectionArea
    return if (unionArea <= 0f) 0f else intersectionArea / unionArea
}
