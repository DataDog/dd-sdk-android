/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect

private const val MIN_INK_ALPHA = 16

/**
 * The smallest rectangle that contains every visible pixel of [bitmap], or null when it is empty.
 */
internal fun inkBoundsOf(bitmap: Bitmap): Rect? {
    val row = IntArray(bitmap.width)
    var ink: Rect? = null
    for (y in 0 until bitmap.height) {
        bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
        val first = row.indexOfFirst { Color.alpha(it) > MIN_INK_ALPHA }
        if (first < 0) {
            continue
        }
        val last = row.indexOfLast { Color.alpha(it) > MIN_INK_ALPHA }
        val current = ink
        if (current == null) {
            ink = Rect(first, y, last + 1, y + 1)
        } else {
            current.union(first, y, last + 1, y + 1)
        }
    }
    return ink
}
