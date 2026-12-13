/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF

/**
 * The parts of a [width] x [height] host that [regions] read, clamped to the host as a crop clamps them. A region
 * outside the host, or one that is empty, reads nothing and is left out.
 */
internal fun hostClipRects(regions: List<Rect>, width: Int, height: Int): List<Rect> = regions.mapNotNull {
    val left = it.left.coerceIn(0, width)
    val top = it.top.coerceIn(0, height)
    val right = it.right.coerceIn(0, width)
    val bottom = it.bottom.coerceIn(0, height)
    if (left < right && top < bottom) Rect(left, top, right, bottom) else null
}

/**
 * Limits [canvas] to [rects], so that a draw into it skips what no crop reads. The rectangles have whole pixel
 * edges, so the clip has no partial coverage; a crop can still differ from one of a full draw by a few color levels
 * in places. No rectangle leaves the canvas as it is.
 */
internal fun clipToRects(canvas: Canvas, rects: List<Rect>) {
    val first = rects.getOrNull(0)
    when {
        first == null -> Unit
        rects.size == 1 -> canvas.clipRect(first)
        else -> canvas.clipPath(Path().apply { rects.forEach { addRect(RectF(it), Path.Direction.CW) } })
    }
}
