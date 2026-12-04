/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import android.graphics.Rect
import com.datadog.android.sdk.integration.sessionreplay.fidelity.FidelityComparator.Cell
import com.datadog.android.sdk.integration.sessionreplay.fidelity.FidelityComparator.ErrorClass
import com.google.gson.JsonObject

/**
 * How well the wireframes of one view match what the screen shows. [ownWireframeTypes] are the
 * types of the wireframes whose id is the view's own; it is empty when Session Replay recorded
 * nothing under that id for the view.
 */
internal class ViewReport(
    val view: ViewInfo,
    val ownWireframeTypes: List<String>,
    val stableBlocks: Int,
    val mismatchedBlocks: Int,
    val meanDeltaE: Double,
    val dominantClass: ErrorClass?,
    val offsetDp: Pair<Float, Float>?
)

/**
 * Attributes the compared blocks to the leaf views they fall in, so that a mismatch can be traced
 * to a view rather than only to a spot on the screen.
 */
internal fun attributeToViews(
    views: List<ViewInfo>,
    cells: List<Cell>,
    wireframes: List<JsonObject>,
    density: Float
): List<ViewReport> {
    val typesById = wireframes.groupBy({ it.get("id").asLong }, { it.get("type")?.asString.orEmpty() })
    return views.map { view ->
        val viewCells = cells.filter { !it.isUnstable && view.bounds.containsCenterOf(it.rect) }
        val mismatched = viewCells.filter { it.errorClass != null }
        val dominantClass = mismatched.groupingBy {
            checkNotNull(it.errorClass)
        }.eachCount().maxByOrNull { it.value }?.key
        val offsetCells = mismatched.filter { it.errorClass == ErrorClass.OFFSET }
        ViewReport(
            view = view,
            ownWireframeTypes = typesById[view.wireframeId].orEmpty(),
            stableBlocks = viewCells.size,
            mismatchedBlocks = mismatched.size,
            meanDeltaE = if (viewCells.isEmpty()) 0.0 else viewCells.map { it.deltaE }.average(),
            dominantClass = dominantClass,
            offsetDp = if (offsetCells.isEmpty()) {
                null
            } else {
                median(offsetCells.map { it.offsetXPx }) / density to median(offsetCells.map { it.offsetYPx }) / density
            }
        )
    }
}

private fun Rect.containsCenterOf(other: Rect): Boolean {
    return contains(other.centerX(), other.centerY())
}

private fun median(values: List<Int>): Float = values.sorted()[values.size / 2].toFloat()
