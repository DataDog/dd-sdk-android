/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.mappers.semantics

import com.datadog.android.internal.compose.ComposeTag
import com.datadog.android.sessionreplay.model.MobileSegment

/**
 * Builds the `permanentId` for a composable tagged with [tag].
 *
 * The prefix namespaces Compose tags away from the structural heatmap identifiers that the
 * View-based recorder mints, so the two can never collide.
 */
private const val TRANSPARENT_COLOR_HEX = "#00000000"
private val TRANSPARENT_TAG_SHAPE_STYLE = MobileSegment.ShapeStyle(
    backgroundColor = TRANSPARENT_COLOR_HEX,
    cornerRadius = 0f
)

internal fun composePermanentIdFor(tag: String): String = ComposeTag.permanentId(tag)

/**
 * Creates a transparent [MobileSegment.Wireframe.ShapeWireframe] carrying [permanentId].
 *
 * The non-null transparent [MobileSegment.ShapeStyle] ensures `WireframeUtils.checkWireframeIsValid`
 * retains the wireframe while keeping `hasOpaqueBackground()` false so it never obscures peers.
 */
internal fun createTransparentComposeTagWireframe(
    id: Long,
    x: Long,
    y: Long,
    width: Long,
    height: Long,
    permanentId: String
): MobileSegment.Wireframe.ShapeWireframe {
    return MobileSegment.Wireframe.ShapeWireframe(
        id = id,
        x = x,
        y = y,
        width = width,
        height = height,
        shapeStyle = TRANSPARENT_TAG_SHAPE_STYLE,
        permanentId = permanentId
    )
}

/**
 * Returns a copy of this wireframe carrying [permanentId].
 *
 * Duplicated from the session-replay module's `copyWithPermanentId`, which is `internal` to that
 * Gradle module and therefore not visible here.
 */
internal fun MobileSegment.Wireframe.copyWithComposePermanentId(
    permanentId: String
): MobileSegment.Wireframe {
    return when (this) {
        is MobileSegment.Wireframe.ShapeWireframe -> this.copy(permanentId = permanentId)
        is MobileSegment.Wireframe.TextWireframe -> this.copy(permanentId = permanentId)
        is MobileSegment.Wireframe.ImageWireframe -> this.copy(permanentId = permanentId)
        is MobileSegment.Wireframe.PlaceholderWireframe -> this.copy(permanentId = permanentId)
        is MobileSegment.Wireframe.WebviewWireframe -> this.copy(permanentId = permanentId)
        is MobileSegment.Wireframe.EmbeddedContentWireframe -> this.copy(permanentId = permanentId)
    }
}
