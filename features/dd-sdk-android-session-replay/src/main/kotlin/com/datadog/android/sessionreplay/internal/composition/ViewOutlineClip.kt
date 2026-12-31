/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.graphics.Outline
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewOutlineProvider
import androidx.annotation.UiThread
import com.datadog.android.internal.system.BuildSdkVersionProvider

/** View-local geometry copied from the outline applied by Android's RenderNode. */
internal class ViewOutlineClip private constructor(val bounds: Rect, val radius: Float) {
    @Suppress("UnsafeThirdPartyFunctionCall") // Draw callers guard creation and clipping of the owned path.
    fun toPath(): Path = Path().apply {
        addRoundRect(RectF(bounds), radius, radius, Path.Direction.CW)
    }

    sealed interface Result {
        class Clip(val clip: ViewOutlineClip) : Result

        object None : Result

        object Unsupported : Result
    }

    companion object {
        // Outline only exposes rectangles and rounded rectangles through the public geometry getters.
        // Android ignores clipToOutline on software-rendered windows and for descendants drawn into an ancestor's
        // software layer bitmap, while still applying a view's own outline clip when compositing its own layer.
        @UiThread
        @Suppress("UnsafeThirdPartyFunctionCall") // Owned outline and rect; the caller guards the app provider.
        fun read(view: View, provider: ViewOutlineProvider, sdkVersion: BuildSdkVersionProvider): Result {
            if ((view.isAttachedToWindow && !view.isHardwareAccelerated) || view.hasSoftwareLayerAncestor()) {
                return Result.None
            }
            val outline = Outline()
            provider.getOutline(view, outline)
            return if (outline.isEmpty || !outline.canClip()) {
                Result.None
            } else if (!sdkVersion.isAtLeastN) {
                Result.Unsupported
            } else {
                val bounds = Rect()
                val isRect = outline.getRect(bounds)
                val radius = outline.radius
                if (isRect && radius.isFinite() && radius >= 0f) {
                    Result.Clip(ViewOutlineClip(bounds, radius))
                } else {
                    Result.Unsupported
                }
            }
        }

        private fun View.hasSoftwareLayerAncestor(): Boolean {
            var ancestor = parent as? View
            while (ancestor != null) {
                if (ancestor.layerType == View.LAYER_TYPE_SOFTWARE) return true
                ancestor = ancestor.parent as? View
            }
            return false
        }
    }
}
