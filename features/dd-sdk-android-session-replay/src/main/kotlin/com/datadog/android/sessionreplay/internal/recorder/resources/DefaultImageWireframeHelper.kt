/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.NinePatchDrawable
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.annotation.UiThread
import androidx.annotation.VisibleForTesting
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.utils.densityNormalized
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.internal.recorder.ViewUtilsInternal
import com.datadog.android.sessionreplay.model.MobileSegment
import com.datadog.android.sessionreplay.recorder.MappingContext
import com.datadog.android.sessionreplay.recorder.resources.DrawableCopier
import com.datadog.android.sessionreplay.utils.AsyncJobStatusCallback
import com.datadog.android.sessionreplay.utils.GlobalBounds
import com.datadog.android.sessionreplay.utils.ImageWireframeHelper
import com.datadog.android.sessionreplay.utils.ViewIdentifierResolver
import java.util.Locale
import kotlin.math.roundToLong

// This should not have a callback but it should just create a placeholder for resourceResolver
// The resourceResolver dependency should be removed from here
// TODO RUM-3795 Remove the resourceResolver dependency from here
@Suppress("TooManyFunctions") // Bitmap, path and drawable factories share privacy and retry state.
internal class DefaultImageWireframeHelper(
    private val logger: InternalLogger,
    private val resourceResolver: ResourceResolver,
    private val viewIdentifierResolver: ViewIdentifierResolver,
    private val viewUtilsInternal: ViewUtilsInternal,
    private val imageTypeResolver: ImageTypeResolver
) : ImageWireframeHelper {
    private var imageProgress: LegacyImageProgress? = null

    internal fun beginImageSnapshot(scope: Any, deadlineNs: Long, nowNs: () -> Long, recapture: () -> Unit) {
        val progress = imageProgress ?: LegacyImageProgress(resourceResolver).also { imageProgress = it }
        progress.begin(scope, deadlineNs, nowNs, recapture)
    }

    internal fun finishImageSnapshot() { imageProgress?.finish() }

    internal fun stopImageSnapshots() {
        imageProgress?.stop()
        imageProgress = null
    }

    @Suppress("ReturnCount")
    @UiThread
    override fun createImageWireframeByPath(
        id: Long,
        globalBounds: GlobalBounds,
        path: Path,
        strokeColor: Int,
        strokeWidth: Int,
        targetWidth: Int,
        targetHeight: Int,
        density: Float,
        isContextualImage: Boolean,
        imagePrivacy: ImagePrivacy,
        asyncJobStatusCallback: AsyncJobStatusCallback,
        clipping: MobileSegment.WireframeClip?,
        shapeStyle: MobileSegment.ShapeStyle?,
        border: MobileSegment.ShapeBorder?,
        customResourceIdCacheKey: String?
    ): MobileSegment.Wireframe {
        if (imagePrivacy == ImagePrivacy.MASK_ALL) {
            return createContentPlaceholderWireframe(
                id = id,
                x = globalBounds.x,
                y = globalBounds.y,
                width = targetWidth.toLong(),
                height = targetHeight.toLong(),
                label = MASK_ALL_CONTENT_LABEL,
                clipping = clipping
            )
        }

        // in case we suspect the image is PII, return a placeholder
        if (shouldMaskContextualImage(
                imagePrivacy = imagePrivacy,
                usePIIPlaceholder = isContextualImage,
                width = targetWidth.densityNormalized(density),
                height = targetHeight.densityNormalized(density)
            )
        ) {
            return createContentPlaceholderWireframe(
                id = id,
                x = globalBounds.x,
                y = globalBounds.y,
                width = targetWidth.toLong(),
                height = targetHeight.toLong(),
                label = MASK_CONTEXTUAL_CONTENT_LABEL,
                clipping = clipping
            )
        }

        val imageWireframe =
            MobileSegment.Wireframe.ImageWireframe(
                id = id,
                x = globalBounds.x,
                y = globalBounds.y,
                width = targetWidth.toLong(),
                height = targetHeight.toLong(),
                shapeStyle = shapeStyle,
                border = border,
                clip = clipping,
                isEmpty = true
            )

        asyncJobStatusCallback.jobStarted()

        resourceResolver.resolveResourceIdFromPath(
            path = path,
            strokeColor = strokeColor,
            strokeWidth = strokeWidth,
            desiredWidth = targetWidth,
            desiredHeight = targetHeight,
            customResourceIdCacheKey = customResourceIdCacheKey,
            resourceResolverCallback = imageCallback(
                id,
                object : ResourceResolverCallback {
                    override fun onSuccess(resourceId: String) {
                        populateResourceIdInWireframe(resourceId, imageWireframe)
                        asyncJobStatusCallback.jobFinished()
                    }

                    override fun onFailure() {
                        asyncJobStatusCallback.jobFinished()
                    }
                }
            ) ?: return imageWireframe
        )

        return imageWireframe
    }

    @Suppress("ReturnCount", "LongMethod")
    @UiThread
    override fun createImageWireframeByBitmap(
        id: Long,
        globalBounds: GlobalBounds,
        bitmap: Bitmap,
        density: Float,
        isContextualImage: Boolean,
        imagePrivacy: ImagePrivacy,
        asyncJobStatusCallback: AsyncJobStatusCallback,
        clipping: MobileSegment.WireframeClip?,
        shapeStyle: MobileSegment.ShapeStyle?,
        border: MobileSegment.ShapeBorder?
    ): MobileSegment.Wireframe {
        if (imagePrivacy == ImagePrivacy.MASK_ALL) {
            return createContentPlaceholderWireframe(
                id = id,
                globalBounds = globalBounds,
                label = MASK_ALL_CONTENT_LABEL
            )
        }

        // in case we suspect the image is PII, return a placeholder
        if (isContextualImage && ImagePrivacy.MASK_LARGE_ONLY == imagePrivacy) {
            return createContentPlaceholderWireframe(
                id = id,
                globalBounds = globalBounds,
                label = MASK_CONTEXTUAL_CONTENT_LABEL
            )
        }

        val imageWireframe = MobileSegment.Wireframe.ImageWireframe(
            id = id,
            globalBounds.x,
            globalBounds.y,
            width = globalBounds.width,
            height = globalBounds.height,
            shapeStyle = shapeStyle,
            border = border,
            clip = clipping,
            isEmpty = true
        )

        asyncJobStatusCallback.jobStarted()

        resourceResolver.resolveResourceIdFromBitmap(
            bitmap = bitmap,
            resourceResolverCallback = imageCallback(
                id,
                object : ResourceResolverCallback {
                    override fun onSuccess(resourceId: String) {
                        populateResourceIdInWireframe(resourceId, imageWireframe)
                        asyncJobStatusCallback.jobFinished()
                    }

                    override fun onFailure() {
                        asyncJobStatusCallback.jobFinished()
                    }
                }
            ) ?: return imageWireframe
        )
        return imageWireframe
    }

    @Suppress("ReturnCount", "LongMethod", "CyclomaticComplexMethod")
    @UiThread
    override fun createImageWireframeByDrawable(
        view: View,
        imagePrivacy: ImagePrivacy,
        currentWireframeIndex: Int,
        x: Long,
        y: Long,
        width: Int,
        height: Int,
        usePIIPlaceholder: Boolean,
        drawable: Drawable,
        drawableCopier: DrawableCopier,
        asyncJobStatusCallback: AsyncJobStatusCallback,
        clipping: MobileSegment.WireframeClip?,
        shapeStyle: MobileSegment.ShapeStyle?,
        border: MobileSegment.ShapeBorder?,
        prefix: String?,
        customResourceIdCacheKey: String?
    ): MobileSegment.Wireframe? {
        val id = viewIdentifierResolver.resolveChildUniqueIdentifier(view, prefix + currentWireframeIndex)
        val insetBackground = if (imagePrivacy != ImagePrivacy.MASK_ALL && !usePIIPlaceholder) {
            resolveInsetTextFieldBackground(view, drawable)
        } else {
            null
        }
        val drawableProperties = insetBackground ?: resolveDrawableProperties(
            view = view,
            drawable = drawable,
            width = width,
            height = height
        )

        if (id == null || !drawableProperties.isValid()) {
            return null
        }

        val resources = view.resources

        if (resources == null) {
            logger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.MAINTAINER,
                { RESOURCES_NULL_ERROR.format(Locale.US, view.javaClass.canonicalName) }
            )

            return null
        }

        val displayMetrics = resources.displayMetrics

        val density = displayMetrics.density
        val bounds = insetBackground?.resolveInsetBounds(view, x, y, density) ?: GlobalBounds(
            x,
            y,
            drawableProperties.drawableWidth.densityNormalized(density).toLong(),
            drawableProperties.drawableHeight.densityNormalized(density).toLong()
        )

        if (imagePrivacy == ImagePrivacy.MASK_ALL) {
            return createContentPlaceholderWireframe(
                id = id,
                x = x,
                y = y,
                width = bounds.width,
                height = bounds.height,
                label = MASK_ALL_CONTENT_LABEL,
                clipping = clipping
            )
        }

        // in case we suspect the image is PII, return a placeholder
        if (shouldMaskContextualImage(imagePrivacy, usePIIPlaceholder, drawable, density)) {
            return createContentPlaceholderWireframe(
                id = id,
                x = x,
                y = y,
                width = bounds.width,
                height = bounds.height,
                label = MASK_CONTEXTUAL_CONTENT_LABEL,
                clipping = clipping
            )
        }

        val imageWireframe =
            MobileSegment.Wireframe.ImageWireframe(
                id = id,
                x = bounds.x,
                y = bounds.y,
                width = bounds.width,
                height = bounds.height,
                shapeStyle = shapeStyle,
                border = border,
                clip = clipping,
                isEmpty = true
            )

        asyncJobStatusCallback.jobStarted()

        val underlineCopier = createUnderlineCopier(insetBackground?.drawable, drawable, drawableCopier)
        resourceResolver.resolveResourceIdFromDrawable(
            resources = resources,
            displayMetrics = displayMetrics,
            originalDrawable = drawableProperties.drawable,
            drawableCopier = underlineCopier ?: drawableCopier,
            drawableWidth = insetBackground?.drawableWidth ?: width,
            drawableHeight = insetBackground?.drawableHeight ?: height,
            customResourceIdCacheKey = customResourceIdCacheKey ?: underlineCopier?.resourceKey(
                drawableProperties.drawable,
                drawableProperties.drawableHeight
            ),
            resourceResolverCallback = imageCallback(
                id,
                object : ResourceResolverCallback {
                    override fun onSuccess(resourceId: String) {
                        populateResourceIdInWireframe(resourceId, imageWireframe)
                        asyncJobStatusCallback.jobFinished()
                    }

                    override fun onFailure() {
                        asyncJobStatusCallback.jobFinished()
                    }
                }
            ) ?: return imageWireframe
        )

        return imageWireframe
    }

    @Suppress("NestedBlockDepth")
    @UiThread
    override fun createCompoundDrawableWireframes(
        textView: TextView,
        mappingContext: MappingContext,
        prevWireframeIndex: Int,
        customResourceIdCacheKey: String?,
        asyncJobStatusCallback: AsyncJobStatusCallback
    ): MutableList<MobileSegment.Wireframe> {
        val result = mutableListOf<MobileSegment.Wireframe>()
        var wireframeIndex = prevWireframeIndex
        val density = mappingContext.systemInformation.screenDensity

        // CompoundDrawables returns an array of indexes in the following order:
        // left, top, right, bottom
        textView.compoundDrawables.forEachIndexed { compoundDrawableIndex, drawable ->
            if (compoundDrawableIndex > CompoundDrawablePositions.entries.size) {
                return@forEachIndexed
            }

            val compoundDrawablePosition = convertIndexToCompoundDrawablePosition(
                compoundDrawableIndex
            ) ?: return@forEachIndexed

            if (drawable != null) {
                val drawableCoordinates = viewUtilsInternal.resolveCompoundDrawableBounds(
                    view = textView,
                    drawable = drawable,
                    pixelsDensity = density,
                    position = compoundDrawablePosition
                )

                val resourceCacheKey = if (customResourceIdCacheKey != null) {
                    "${customResourceIdCacheKey}_$compoundDrawableIndex"
                } else {
                    null
                }

                createImageWireframeByDrawable(
                    view = textView,
                    imagePrivacy = mappingContext.imagePrivacy,
                    currentWireframeIndex = ++wireframeIndex,
                    x = drawableCoordinates.x,
                    y = drawableCoordinates.y,
                    width = drawable.intrinsicWidth,
                    height = drawable.intrinsicHeight,
                    drawable = drawable,
                    shapeStyle = null,
                    border = null,
                    usePIIPlaceholder = true,
                    clipping = MobileSegment.WireframeClip(),
                    customResourceIdCacheKey = resourceCacheKey,
                    asyncJobStatusCallback = asyncJobStatusCallback
                )?.let { resultWireframe ->
                    result.add(resultWireframe)
                }
            }
        }

        return result
    }

    private fun createUnderlineCopier(
        underline: Drawable?,
        background: Drawable,
        delegate: DrawableCopier
    ): UnderlineDrawableCopier? {
        return (underline as? NinePatchDrawable)?.let {
            UnderlineDrawableCopier(delegate, background.state, it.paint.colorFilter)
        }
    }

    private fun resolveInsetTextFieldBackground(view: View, drawable: Drawable): DrawableProperties? {
        if (view !is EditText || drawable !is InsetDrawable || drawable !== view.background) return null

        return (drawable.drawable?.current as? NinePatchDrawable)?.let { underline ->
            // The selected nine-patch contains the current underline at the bounds assigned by the inset wrapper.
            val underlineBounds = underline.bounds
            val backgroundBounds = drawable.bounds
            DrawableProperties(
                drawable = underline,
                drawableWidth = underlineBounds.width(),
                drawableHeight = underlineBounds.height(),
                leftOffset = underlineBounds.left - backgroundBounds.left,
                topOffset = underlineBounds.top - backgroundBounds.top
            ).takeIf { it.isValid() }
        }
    }

    private fun imageCallback(id: Long, receiver: ResourceResolverCallback): ResourceResolverCallback? {
        val progress = imageProgress ?: return receiver
        return progress.callback(id, receiver)
    }

    private fun resolveDrawableProperties(view: View, drawable: Drawable, width: Int, height: Int): DrawableProperties {
        return when (drawable) {
            is LayerDrawable -> {
                if (drawable.numberOfLayers > 0) {
                    @Suppress("UnsafeThirdPartyFunctionCall") // Can't be out of bounds
                    resolveDrawableProperties(view, drawable.getDrawable(0), width, height)
                } else {
                    DrawableProperties(drawable, drawable.intrinsicWidth, drawable.intrinsicHeight)
                }
            }

            is InsetDrawable -> {
                val internalDrawable = drawable.drawable
                if (internalDrawable != null) {
                    resolveDrawableProperties(
                        view = view,
                        drawable = internalDrawable,
                        width = width,
                        height = height
                    )
                } else {
                    DrawableProperties(drawable, drawable.intrinsicWidth, drawable.intrinsicHeight)
                }
            }

            else -> DrawableProperties(drawable, width, height)
        }
    }

    private fun createContentPlaceholderWireframe(
        id: Long,
        globalBounds: GlobalBounds,
        label: String
    ): MobileSegment.Wireframe.PlaceholderWireframe {
        return MobileSegment.Wireframe.PlaceholderWireframe(
            id,
            globalBounds.x,
            globalBounds.y,
            globalBounds.width,
            globalBounds.height,
            label = label
        )
    }

    private fun createContentPlaceholderWireframe(
        id: Long,
        x: Long,
        y: Long,
        width: Long,
        height: Long,
        label: String,
        clipping: MobileSegment.WireframeClip?
    ): MobileSegment.Wireframe.PlaceholderWireframe {
        return MobileSegment.Wireframe.PlaceholderWireframe(
            id,
            x,
            y,
            width,
            height,
            label = label,
            clip = clipping
        )
    }

    @Suppress("MagicNumber")
    private fun convertIndexToCompoundDrawablePosition(compoundDrawableIndex: Int): CompoundDrawablePositions? {
        return when (compoundDrawableIndex) {
            0 -> CompoundDrawablePositions.LEFT
            1 -> CompoundDrawablePositions.TOP
            2 -> CompoundDrawablePositions.RIGHT
            3 -> CompoundDrawablePositions.BOTTOM
            else -> null
        }
    }

    private fun shouldMaskContextualImage(
        imagePrivacy: ImagePrivacy,
        usePIIPlaceholder: Boolean,
        width: Int,
        height: Int
    ): Boolean =
        imagePrivacy == ImagePrivacy.MASK_LARGE_ONLY &&
            usePIIPlaceholder &&
            imageTypeResolver.isPIIByDimensions(width, height)

    private fun shouldMaskContextualImage(
        imagePrivacy: ImagePrivacy,
        usePIIPlaceholder: Boolean,
        drawable: Drawable,
        density: Float
    ): Boolean =
        imagePrivacy == ImagePrivacy.MASK_LARGE_ONLY &&
            usePIIPlaceholder &&
            imageTypeResolver.isDrawablePII(drawable, density)

    internal enum class CompoundDrawablePositions {
        LEFT,
        TOP,
        RIGHT,
        BOTTOM
    }

    private data class DrawableProperties(
        val drawable: Drawable,
        val drawableWidth: Int,
        val drawableHeight: Int,
        val leftOffset: Int = 0,
        val topOffset: Int = 0
    ) {
        fun isValid(): Boolean {
            return drawableWidth > 0 && drawableHeight > 0
        }

        fun resolveInsetBounds(view: View, x: Long, y: Long, density: Float): GlobalBounds {
            val coordinates = IntArray(2)
            @Suppress("UnsafeThirdPartyFunctionCall") // The array has room for both screen coordinates.
            view.getLocationOnScreen(coordinates)
            val inverseDensity = if (density == 0f) 1f else 1f / density
            val leftPx = coordinates[0] + leftOffset
            val topPx = coordinates[1] + topOffset
            val left = (leftPx * inverseDensity).roundToLong()
            val top = (topPx * inverseDensity).roundToLong()
            val right = ((leftPx + drawableWidth) * inverseDensity).roundToLong()
            val bottom = ((topPx + drawableHeight) * inverseDensity).roundToLong()

            // Preserve any translation supplied by the mapper from the view's whole-dp origin.
            val viewX = (coordinates[0] * inverseDensity).toLong()
            val viewY = (coordinates[1] * inverseDensity).toLong()
            return GlobalBounds(
                x = left + (x - viewX),
                y = top + (y - viewY),
                width = right - left,
                height = bottom - top
            )
        }
    }

    private fun populateResourceIdInWireframe(
        resourceId: String,
        wireframe: MobileSegment.Wireframe.ImageWireframe
    ) {
        wireframe.resourceId = resourceId
        wireframe.isEmpty = false
    }

    internal companion object {

        @VisibleForTesting
        internal const val MASK_CONTEXTUAL_CONTENT_LABEL = "Content Image"

        @VisibleForTesting
        internal const val MASK_ALL_CONTENT_LABEL = "Image"

        @VisibleForTesting
        internal const val RESOURCES_NULL_ERROR = "Resources is null for view %s"
    }
}
