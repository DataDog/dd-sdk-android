/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.mapper

import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.View
import android.view.ViewGroup
import androidx.annotation.UiThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.model.MobileSegment
import com.datadog.android.sessionreplay.recorder.MappingContext
import com.datadog.android.sessionreplay.recorder.mapper.BaseAsyncBackgroundWireframeMapper.Companion.PREFIX_BACKGROUND_DRAWABLE
import com.datadog.android.sessionreplay.recorder.mapper.BaseWireframeMapper
import com.datadog.android.sessionreplay.utils.AsyncJobStatusCallback
import com.datadog.android.sessionreplay.utils.ColorStringFormatter
import com.datadog.android.sessionreplay.utils.DrawableToColorMapper
import com.datadog.android.sessionreplay.utils.ViewBoundsResolver
import com.datadog.android.sessionreplay.utils.ViewIdentifierResolver

internal class ViewWireframeMapper(
    viewIdentifierResolver: ViewIdentifierResolver,
    colorStringFormatter: ColorStringFormatter,
    viewBoundsResolver: ViewBoundsResolver,
    drawableToColorMapper: DrawableToColorMapper
) : BaseWireframeMapper<View>(
    viewIdentifierResolver,
    colorStringFormatter,
    viewBoundsResolver,
    drawableToColorMapper
) {
    @UiThread
    override fun map(
        view: View,
        mappingContext: MappingContext,
        asyncJobStatusCallback: AsyncJobStatusCallback,
        internalLogger: InternalLogger
    ): List<MobileSegment.Wireframe> {
        val background = view.background ?: return emptyList()
        val shapeStyle = resolveShapeStyle(background, view.alpha, internalLogger)
        val bounds = viewBoundsResolver.resolveViewGlobalBounds(
            view,
            mappingContext.systemInformation.screenDensity
        )

        val wireframe = when {
            shapeStyle != null -> MobileSegment.Wireframe.ShapeWireframe(
                resolveViewId(view),
                bounds.x,
                bounds.y,
                bounds.width,
                bounds.height,
                shapeStyle = shapeStyle,
                border = null
            )
            view is ViewGroup && isShapeDrawable(background) ->
                mappingContext.imageWireframeHelper.createImageWireframeByDrawable(
                    view = view,
                    imagePrivacy = mappingContext.imagePrivacy,
                    currentWireframeIndex = 0,
                    x = bounds.x,
                    y = bounds.y,
                    width = view.width,
                    height = view.height,
                    usePIIPlaceholder = false,
                    drawable = background,
                    asyncJobStatusCallback = asyncJobStatusCallback,
                    clipping = MobileSegment.WireframeClip(),
                    prefix = PREFIX_BACKGROUND_DRAWABLE,
                    customResourceIdCacheKey = null
                )
            else -> null
        }
        return listOfNotNull(wireframe)
    }

    private fun isShapeDrawable(drawable: Drawable): Boolean {
        // The fallback only captures Android's own shapes, including an inset around a shape.
        return when (drawable.javaClass) {
            GradientDrawable::class.java -> true
            InsetDrawable::class.java -> (drawable as InsetDrawable).drawable?.javaClass == GradientDrawable::class.java
            else -> false
        }
    }
}
