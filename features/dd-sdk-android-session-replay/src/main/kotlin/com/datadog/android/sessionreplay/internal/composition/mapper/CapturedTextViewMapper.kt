/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition.mapper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.core.text.TextDirectionHeuristicsCompat
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedAlignment
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedHorizontalAlignment
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CapturedPadding
import com.datadog.android.internal.sessionreplay.composition.CapturedTextPosition
import com.datadog.android.internal.sessionreplay.composition.CapturedTextStyle
import com.datadog.android.internal.sessionreplay.composition.CapturedTruncationMode
import com.datadog.android.internal.sessionreplay.composition.CapturedVerticalAlignment
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.internal.utils.densityNormalized
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCapture
import com.datadog.android.sessionreplay.internal.composition.PixelCaptureKind
import com.datadog.android.sessionreplay.internal.composition.toCaptured
import com.datadog.android.sessionreplay.internal.recorder.obfuscator.StringObfuscator
import com.datadog.android.sessionreplay.recorder.mapper.TextViewMapper.Companion.FIXED_INPUT_MASK
import com.datadog.android.sessionreplay.utils.ColorStringFormatter
import com.datadog.android.sessionreplay.utils.DefaultColorStringFormatter
import com.datadog.android.sessionreplay.utils.DefaultViewBoundsResolver
import com.datadog.android.sessionreplay.utils.GlobalBounds
import com.datadog.android.sessionreplay.utils.ViewBoundsResolver
import kotlin.math.abs

/**
 * Copies text and styling on the UI thread for worker-side construction.
 * Drawable rasters use detection when available; otherwise they follow legacy image behavior.
 * Detector-refused rasters are skipped before drawing.
 */
internal open class CapturedTextViewMapper<T : TextView>(
    private val viewBoundsResolver: ViewBoundsResolver = DefaultViewBoundsResolver,
    private val colorStringFormatter: ColorStringFormatter = DefaultColorStringFormatter,
    private val backgroundShapeStyleResolver: CapturedBackgroundShapeStyleResolver,
    private val internalLogger: InternalLogger,
    private val backgroundRasterizer: ViewBackgroundRasterizer = DefaultViewBackgroundRasterizer(internalLogger),
    private val compoundDrawableRasterizer: CompoundDrawableRasterizer =
        DefaultCompoundDrawableRasterizer(internalLogger),
    private val canMaskText: Boolean = false,
    private val canDetectSize: (widthPx: Int, heightPx: Int) -> Boolean = { _, _ -> true },
    private val textRasterizer: TextViewTextRasterizer = DefaultTextViewTextRasterizer(internalLogger),
    private val isStandardTypeface: (Typeface) -> Boolean = ::isStandardTextTypeface
) : CapturedViewMapper<T> {

    // The mapper belongs to one recording session and is accessed by UI-thread traversal.
    private var hasReportedUnsupportedFont = false

    override fun map(view: T, mappingContext: CapturedMappingContext): CapturedViewMapperResult =
        capture(view, mappingContext).map(mappingContext)

    override fun capture(view: T, mappingContext: CapturedMappingContext): CapturedViewData {
        val layout = view.layout
        val hasLayout = layout != null
        val bounds = mappingContext.bounds
            ?: viewBoundsResolver.resolveViewGlobalBounds(view, mappingContext.screenDensity).toCaptured()
        val background = backgroundShapeStyleResolver.capture(view)
        val capturedText = resolveCapturedText(
            view,
            mappingContext.textAndInputPrivacy,
            isOption = mappingContext.hasOptionSelectorParent
        )
        val isLayoutRtl = view.layoutDirection == TextView.LAYOUT_DIRECTION_RTL
        return CapturedTextViewData(
            bounds = bounds,
            text = if (mappingContext.hasOptionSelectorParent &&
                mappingContext.textAndInputPrivacy != TextAndInputPrivacy.MASK_SENSITIVE_INPUTS
            ) {
                "***"
            } else {
                capturedText.value
            },
            background = background,
            backgroundWireframes = if (background == null && !backgroundShapeStyleResolver.isFullyTransparent(view)) {
                resolveBackgroundWireframe(view, mappingContext, bounds)
            } else {
                emptyList()
            },
            compoundDrawableWireframes = resolveCompoundDrawableWireframes(view, mappingContext, bounds),
            textPixels = captureTextPixels(view, mappingContext, bounds),
            family = resolveFontFamily(view.typeface),
            textSizePx = view.textSize.toLong(),
            textColor = if (view.text.isNullOrEmpty()) {
                if (view.hintTextColors != null) view.currentHintTextColor else view.currentTextColor
            } else {
                view.currentTextColor
            },
            truncationMode = when (view.ellipsize) {
                TextUtils.TruncateAt.START -> CapturedTruncationMode.HEAD
                TextUtils.TruncateAt.END -> CapturedTruncationMode.TAIL
                TextUtils.TruncateAt.MIDDLE -> CapturedTruncationMode.MIDDLE
                TextUtils.TruncateAt.MARQUEE -> CapturedTruncationMode.CLIP
                null -> null
            },
            paddingTopPx = if (hasLayout) view.totalPaddingTop else view.paddingTop,
            paddingBottomPx = if (hasLayout) view.totalPaddingBottom else view.paddingBottom,
            paddingLeftPx = if (hasLayout) view.totalPaddingLeft else view.paddingLeft,
            paddingRightPx = if (hasLayout) view.totalPaddingRight else view.paddingRight,
            textAlignment = view.textAlignment,
            gravity = view.gravity,
            // Masked text must not reveal its script through alignment.
            isParagraphRtl = if (capturedText.isMasked) isLayoutRtl else isParagraphRtl(view),
            isLayoutRtl = isLayoutRtl,
            hasLayout = hasLayout,
            colorStringFormatter = colorStringFormatter
        )
    }

    private fun resolveFontFamily(typeface: Typeface?): String {
        return when (typeface) {
            Typeface.SANS_SERIF -> SANS_SERIF_FAMILY_NAME
            Typeface.MONOSPACE -> MONOSPACE_FAMILY_NAME
            Typeface.SERIF -> SERIF_FAMILY_NAME
            null, Typeface.DEFAULT, Typeface.DEFAULT_BOLD -> SANS_SERIF_FAMILY_NAME
            else -> {
                @Suppress("UnsafeThirdPartyFunctionCall") // Typeface.style is a valid defaultFromStyle index.
                val shouldReportFallback = !hasReportedUnsupportedFont &&
                    typeface != Typeface.defaultFromStyle(typeface.style)
                if (shouldReportFallback) {
                    // Guard before logging so later frames create no messages or telemetry properties.
                    hasReportedUnsupportedFont = true
                    internalLogger.log(
                        level = InternalLogger.Level.INFO,
                        target = InternalLogger.Target.TELEMETRY,
                        messageBuilder = { UNSUPPORTED_FONT_FAMILY_MESSAGE },
                        onlyOnce = true
                    )
                }
                SANS_SERIF_FAMILY_NAME
            }
        }
    }

    @Suppress("ReturnCount") // Reject supported fonts and protected text before allocating glyph pixels.
    private fun captureTextPixels(
        view: T,
        mappingContext: CapturedMappingContext,
        bounds: CapturedBounds
    ): CapturedWireframe.Pixel? {
        val typeface = view.typeface ?: return null
        val unsupportedFont = !isStandardTypeface(typeface) || typeface.isBold || typeface.isItalic
        // The wire font model has no weight or letter-spacing field. As for Compose text, Material's
        // type scale (medium weight, letter spacing up to 0.5sp) stays structured: rasterizing it would
        // turn nearly every TextView into an image. Font padding, on by default, only shifts glyphs
        // inside the layout that the text position already approximates, so it stays structured too.
        if (!unsupportedFont && !hasWideLetterSpacing(view)) return null
        val input = view is EditText || view.transformationMethod is PasswordTransformationMethod
        val protectedText = mappingContext.textAndInputPrivacy == TextAndInputPrivacy.MASK_ALL ||
            mappingContext.hasOptionSelectorParent || input
        if (protectedText || view.text.isNullOrEmpty()) return null
        val displayMetrics = view.resources.displayMetrics
        val screenArea = displayMetrics.widthPixels.toLong() * displayMetrics.heightPixels.toLong()
        if (PixelCaptureEligibility.isTooLargeToCapture(view.width.toLong() * view.height, screenArea)) return null
        val bitmap = textRasterizer.rasterize(view) ?: return null
        // A dedicated owner keeps this image distinct from the background's imageWireframe(ownerIdentity).
        val textOwner = mappingContext.identityFactory.layer(mappingContext.ownerIdentity, TEXT_PIXELS_LAYER_ID)
        val identity = mappingContext.identityFactory.imageWireframe(textOwner)
        mappingContext.pendingPixelCaptureSink.register(
            PendingPixelCapture(identity, mappingContext.ownerIdentity, bitmap, kind = PixelCaptureKind.TEXT_ONLY)
        )
        return CapturedWireframe.Pixel(identity, bounds, resource = PixelResource.Unresolved)
    }

    @Suppress("ReturnCount")
    private fun resolveBackgroundWireframe(
        view: T,
        mappingContext: CapturedMappingContext,
        capturedBounds: CapturedBounds
    ): List<CapturedWireframe> {
        val background = view.background
        if (background == null || view.width <= 0 || view.height <= 0) return emptyList()

        val isMasked = PixelCaptureEligibility.isBackgroundMasked(
            mappingContext.imagePrivacy,
            background,
            mappingContext.screenDensity
        )
        if (isMasked) return emptyList()

        val displayMetrics = view.resources.displayMetrics
        val screenArea = displayMetrics.widthPixels.toLong() * displayMetrics.heightPixels.toLong()
        val viewArea = view.width.toLong() * view.height.toLong()
        if (PixelCaptureEligibility.isTooLargeToCapture(viewArea, screenArea)) return emptyList()
        if (isRefusedByDetection(view.width, view.height)) {
            return listOf(undetectablePlaceholder(mappingContext, mappingContext.ownerIdentity, capturedBounds))
        }

        val bitmap = backgroundRasterizer.rasterize(view) ?: return emptyList()
        val identity = mappingContext.identityFactory.imageWireframe(mappingContext.ownerIdentity)
        mappingContext.pendingPixelCaptureSink.register(
            PendingPixelCapture(
                wireframeIdentity = identity,
                ownerIdentity = mappingContext.ownerIdentity,
                bitmap = bitmap,
                skipsTextDetection = !canMaskText
            )
        )
        return listOf(
            CapturedWireframe.Pixel(
                identity = identity,
                bounds = capturedBounds,
                resource = PixelResource.Unresolved
            )
        )
    }

    /**
     * Ported from legacy `ViewUtilsInternal.resolveCompoundDrawableBounds`'s positioning math, with
     * the offsets [TextView] itself draws them at: `compoundDrawables` is always ordered
     * [left, top, right, bottom], each pinned to its own edge (inset by that edge's physical padding)
     * on the main axis and centered on the cross axis within what the compound paddings leave.
     * Uses [PixelCaptureEligibility.placeholderLabelFor] - the "ordinary image" gate, not
     * [PixelCaptureEligibility.placeholderLabelForBackground] - since a compound drawable is real
     * icon/image content, not decorative chrome, matching legacy's `usePIIPlaceholder = true` for
     * this same call site.
     *
     * Each icon is sized from its bounds, as [TextView] sizes and draws it: they need not match its
     * intrinsic size (`setCompoundDrawables` keeps whatever bounds the app assigned). Image privacy
     * still judges it by both, as legacy judges it by its intrinsic size.
     */
    private fun resolveCompoundDrawableWireframes(
        view: T,
        mappingContext: CapturedMappingContext,
        viewBounds: CapturedBounds
    ): List<CapturedWireframe> {
        val drawables = view.compoundDrawables
        if (drawables.all { it == null }) return emptyList()

        val density = mappingContext.screenDensity / mappingContext.viewScale
        // The slots are absolute, so they take the physical paddings: start and end swap sides in RTL.
        val paddingLeft = view.paddingLeft.densityNormalized(density).toLong()
        val paddingTop = view.paddingTop.densityNormalized(density).toLong()
        val paddingRight = view.paddingRight.densityNormalized(density).toLong()
        val paddingBottom = view.paddingBottom.densityNormalized(density).toLong()
        // Compound paddings also hold back the perpendicular icons, which an icon is centered around.
        val compoundPaddingLeft = view.compoundPaddingLeft.densityNormalized(density).toLong()
        val compoundPaddingTop = view.compoundPaddingTop.densityNormalized(density).toLong()
        val contentWidth = viewBounds.width - compoundPaddingLeft -
            view.compoundPaddingRight.densityNormalized(density).toLong()
        val contentHeight = viewBounds.height - compoundPaddingTop -
            view.compoundPaddingBottom.densityNormalized(density).toLong()
        val displayMetrics = view.resources.displayMetrics
        val screenAreaPx = displayMetrics.widthPixels.toLong() * displayMetrics.heightPixels.toLong()

        return drawables.mapIndexedNotNull { index, drawable ->
            if (drawable == null || drawable.boundsWidthPx <= 0 || drawable.boundsHeightPx <= 0) {
                return@mapIndexedNotNull null
            }

            val widthDp = drawable.boundsWidthPx.densityNormalized(density).toLong()
            val heightDp = drawable.boundsHeightPx.densityNormalized(density).toLong()
            val centeredX = compoundPaddingLeft + centerOffset(contentWidth, widthDp)
            val centeredY = compoundPaddingTop + centerOffset(contentHeight, heightDp)
            val offset = when (index) {
                LEFT_DRAWABLE_INDEX -> paddingLeft to centeredY
                TOP_DRAWABLE_INDEX -> centeredX to paddingTop
                RIGHT_DRAWABLE_INDEX -> (viewBounds.width - (widthDp + paddingRight)) to centeredY
                BOTTOM_DRAWABLE_INDEX -> centeredX to (viewBounds.height - (heightDp + paddingBottom))
                else -> return@mapIndexedNotNull null
            }

            // TextView draws the drawable as is within its slot, so a bounds origin offsets the icon.
            val iconBounds = CapturedBounds(
                x = viewBounds.x + offset.first + drawable.boundsLeftPx.densityNormalized(density).toLong(),
                y = viewBounds.y + offset.second + drawable.boundsTopPx.densityNormalized(density).toLong(),
                width = widthDp,
                height = heightDp
            )

            // A dedicated per-slot owner, not mappingContext.ownerIdentity directly: imageWireframe/
            // placeholderWireframe mint exactly one identity per owner (every other call site in this
            // class calls each at most once), so reusing the view's own owner identity here would
            // collide with resolveBackgroundWireframe's imageWireframe(ownerIdentity) call - both
            // wireframes would land on the same wire id and one would silently clobber the other.
            val slotOwner = mappingContext.identityFactory.layer(
                mappingContext.ownerIdentity,
                "compound-drawable-$index"
            )

            resolveCompoundDrawableWireframe(mappingContext, slotOwner, drawable, iconBounds, screenAreaPx)
        }
    }

    @Suppress("ReturnCount")
    private fun resolveCompoundDrawableWireframe(
        mappingContext: CapturedMappingContext,
        slotOwner: CapturedIdentity,
        drawable: Drawable,
        iconBounds: CapturedBounds,
        screenAreaPx: Long
    ): CapturedWireframe? {
        val boundsDp = GlobalBounds(iconBounds.x, iconBounds.y, iconBounds.width, iconBounds.height)
        val placeholderLabel = PixelCaptureEligibility.placeholderLabelFor(
            mappingContext.imagePrivacy,
            boundsDp,
            drawable,
            mappingContext.screenDensity
        )
        if (placeholderLabel != null) {
            return CapturedWireframe.PrivacyPlaceholder(
                identity = mappingContext.identityFactory.placeholderWireframe(slotOwner),
                bounds = iconBounds,
                label = placeholderLabel
            )
        }

        val candidateAreaPx = drawable.boundsWidthPx.toLong() * drawable.boundsHeightPx.toLong()
        if (PixelCaptureEligibility.isTooLargeToCapture(candidateAreaPx, screenAreaPx)) return null
        if (isRefusedByDetection(drawable.boundsWidthPx, drawable.boundsHeightPx)) {
            return undetectablePlaceholder(mappingContext, slotOwner, iconBounds)
        }

        val bitmap = compoundDrawableRasterizer.rasterize(
            drawable,
            drawable.boundsWidthPx,
            drawable.boundsHeightPx
        ) ?: return null
        val identity = mappingContext.identityFactory.imageWireframe(slotOwner)
        mappingContext.pendingPixelCaptureSink.register(
            PendingPixelCapture(
                wireframeIdentity = identity,
                ownerIdentity = slotOwner,
                bitmap = bitmap,
                skipsTextDetection = !canMaskText
            )
        )
        return CapturedWireframe.Pixel(
            identity = identity,
            bounds = iconBounds,
            resource = PixelResource.Unresolved
        )
    }

    // As in the legacy TextViewMapper, the text of an option is a choice the user makes, so it is masked as an input.
    protected open fun resolveCapturedText(
        view: T,
        textAndInputPrivacy: TextAndInputPrivacy,
        isOption: Boolean
    ): CapturedText {
        val text = resolveLayoutText(view)
        return when (textAndInputPrivacy) {
            TextAndInputPrivacy.MASK_SENSITIVE_INPUTS -> CapturedText(text, isMasked = false)
            TextAndInputPrivacy.MASK_ALL_INPUTS -> if (isOption) {
                CapturedText(FIXED_INPUT_MASK, isMasked = true)
            } else {
                CapturedText(text, isMasked = false)
            }
            TextAndInputPrivacy.MASK_ALL -> if (isOption) {
                CapturedText(FIXED_INPUT_MASK, isMasked = true)
            } else {
                CapturedText(StringObfuscator.getStringObfuscator().obfuscate(text), isMasked = true)
            }
        }
    }

    private fun isParagraphRtl(textView: TextView): Boolean {
        val layout = textView.layout
        if (layout != null && layout.lineCount > 0) {
            @Suppress("UnsafeThirdPartyFunctionCall") // The first line exists.
            return layout.getParagraphDirection(0) < 0
        }

        val heuristic = when (textView.textDirection) {
            TextView.TEXT_DIRECTION_LTR -> TextDirectionHeuristicsCompat.LTR
            TextView.TEXT_DIRECTION_RTL -> TextDirectionHeuristicsCompat.RTL
            TextView.TEXT_DIRECTION_ANY_RTL -> TextDirectionHeuristicsCompat.ANYRTL_LTR
            TextView.TEXT_DIRECTION_LOCALE -> TextDirectionHeuristicsCompat.LOCALE
            TextView.TEXT_DIRECTION_FIRST_STRONG_LTR -> TextDirectionHeuristicsCompat.FIRSTSTRONG_LTR
            TextView.TEXT_DIRECTION_FIRST_STRONG_RTL -> TextDirectionHeuristicsCompat.FIRSTSTRONG_RTL
            else -> if (textView.layoutDirection == TextView.LAYOUT_DIRECTION_RTL) {
                TextDirectionHeuristicsCompat.FIRSTSTRONG_RTL
            } else {
                TextDirectionHeuristicsCompat.FIRSTSTRONG_LTR
            }
        }
        val text = resolveLayoutText(textView)
        @Suppress("UnsafeThirdPartyFunctionCall") // Range covers the captured string.
        return heuristic.isRtl(text, 0, text.length)
    }

    private fun isRefusedByDetection(widthPx: Int, heightPx: Int): Boolean =
        canMaskText && !PixelCaptureEligibility.canDetectRaster(widthPx, heightPx, canDetectSize)

    private fun undetectablePlaceholder(
        mappingContext: CapturedMappingContext,
        owner: CapturedIdentity,
        bounds: CapturedBounds
    ) = CapturedWireframe.PrivacyPlaceholder(
        identity = mappingContext.identityFactory.placeholderWireframe(owner),
        bounds = bounds,
        label = PixelCaptureEligibility.MASK_ALL_CONTENT_LABEL
    )

    /** The text copied for replay, and whether it replaces the original. */
    protected class CapturedText(val value: String, val isMasked: Boolean)

    private companion object {
        const val UNSUPPORTED_FONT_FAMILY_MESSAGE = "Unable to resolve text font family; using sans-serif fallback"
        const val SANS_SERIF_FAMILY_NAME = "roboto, sans-serif"
        const val SERIF_FAMILY_NAME = "serif"
        const val MONOSPACE_FAMILY_NAME = "monospace"
    }
}

private data class CapturedTextViewData(
    val bounds: CapturedBounds,
    val text: String,
    val background: CapturedBackgroundColor?,
    val backgroundWireframes: List<CapturedWireframe>,
    val compoundDrawableWireframes: List<CapturedWireframe>,
    val textPixels: CapturedWireframe.Pixel?,
    val family: String,
    val textSizePx: Long,
    val textColor: Int,
    val truncationMode: CapturedTruncationMode?,
    val paddingTopPx: Int,
    val paddingBottomPx: Int,
    val paddingLeftPx: Int,
    val paddingRightPx: Int,
    val textAlignment: Int,
    val gravity: Int,
    val isParagraphRtl: Boolean,
    val isLayoutRtl: Boolean,
    val hasLayout: Boolean,
    val colorStringFormatter: ColorStringFormatter
) : CapturedViewData {
    override val isOcclusionBounded: Boolean get() = compoundDrawableWireframes.isEmpty()
    override val hasOpaqueBackground: Boolean get() = background?.isOpaque == true

    override fun map(mappingContext: CapturedMappingContext): CapturedViewMapperResult {
        val wireframes = mutableListOf<CapturedWireframe>()
        background?.let {
            wireframes += CapturedWireframe.Shape(
                identity = mappingContext.identityFactory.shapeWireframe(mappingContext.ownerIdentity),
                bounds = bounds,
                style = it.resolve()
            )
        }
        wireframes += backgroundWireframes
        val density = mappingContext.screenDensity / mappingContext.viewScale
        wireframes += textPixels ?: CapturedWireframe.Text(
            identity = mappingContext.identityFactory.textWireframe(mappingContext.ownerIdentity),
            bounds = bounds,
            text = text,
            textStyle = CapturedTextStyle(
                family = family,
                size = textSizePx.densityNormalized(density),
                color = colorStringFormatter.formatColorAsHexString(textColor),
                truncationMode = truncationMode
            ),
            textPosition = CapturedTextPosition(
                padding = CapturedPadding(
                    top = paddingTopPx.densityNormalized(density).toLong(),
                    bottom = paddingBottomPx.densityNormalized(density).toLong(),
                    left = paddingLeftPx.densityNormalized(density).toLong(),
                    right = paddingRightPx.densityNormalized(density).toLong()
                ),
                alignment = resolveAlignment()
            )
        )
        wireframes += compoundDrawableWireframes
        return CapturedViewMapperResult.Wireframes(wireframes)
    }

    private fun resolveAlignment(): CapturedAlignment {
        val horizontal = when (textAlignment) {
            TextView.TEXT_ALIGNMENT_CENTER -> CapturedHorizontalAlignment.CENTER
            TextView.TEXT_ALIGNMENT_TEXT_START -> relativeAlignment(isParagraphRtl, isEnd = false)
            TextView.TEXT_ALIGNMENT_TEXT_END -> relativeAlignment(isParagraphRtl, isEnd = true)
            TextView.TEXT_ALIGNMENT_VIEW_START -> relativeAlignment(isLayoutRtl, isEnd = false)
            TextView.TEXT_ALIGNMENT_VIEW_END -> relativeAlignment(isLayoutRtl, isEnd = true)
            TextView.TEXT_ALIGNMENT_GRAVITY -> return resolveAlignmentFromGravity()
            else -> CapturedHorizontalAlignment.LEFT
        }
        val vertical = if (hasLayout) CapturedVerticalAlignment.CENTER else resolveVerticalAlignment(gravity)
        return CapturedAlignment(horizontal, vertical)
    }

    private fun resolveAlignmentFromGravity(): CapturedAlignment {
        val horizontal = when (gravity.and(Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)) {
            Gravity.START -> relativeAlignment(isParagraphRtl, isEnd = false)
            Gravity.END -> relativeAlignment(isParagraphRtl, isEnd = true)
            Gravity.RIGHT -> CapturedHorizontalAlignment.RIGHT
            Gravity.CENTER_HORIZONTAL -> CapturedHorizontalAlignment.CENTER
            else -> CapturedHorizontalAlignment.LEFT
        }
        return CapturedAlignment(horizontal, resolveVerticalAlignment(gravity))
    }
}

private fun isStandardTextTypeface(typeface: Typeface): Boolean = when (typeface) {
    Typeface.DEFAULT, Typeface.SANS_SERIF, Typeface.SERIF, Typeface.MONOSPACE, MEDIUM_SANS_SERIF -> true
    else -> false
}

// TextView resolves the `sans-serif-medium` family to this cached instance, as Material titles use it.
private val MEDIUM_SANS_SERIF: Typeface? by lazy(LazyThreadSafetyMode.PUBLICATION) {
    Typeface.create(MEDIUM_SANS_SERIF_FAMILY, Typeface.NORMAL)
}

// The sp-to-px scale of the view's text size; non-linear font scaling barely moves a 0.5sp threshold.
@Suppress("DEPRECATION")
private fun hasWideLetterSpacing(view: TextView): Boolean = abs(view.letterSpacing * view.textSize) >
    MAX_STRUCTURED_LETTER_SPACING_SP * view.resources.displayMetrics.scaledDensity

private fun relativeAlignment(isRtl: Boolean, isEnd: Boolean): CapturedHorizontalAlignment =
    if (isRtl != isEnd) CapturedHorizontalAlignment.RIGHT else CapturedHorizontalAlignment.LEFT

private fun resolveVerticalAlignment(gravity: Int): CapturedVerticalAlignment =
    when (gravity.and(Gravity.VERTICAL_GRAVITY_MASK)) {
        Gravity.TOP -> CapturedVerticalAlignment.TOP
        Gravity.BOTTOM -> CapturedVerticalAlignment.BOTTOM
        else -> CapturedVerticalAlignment.CENTER
    }

private fun resolveLayoutText(textView: TextView): String =
    (textView.layout?.text ?: textView.text)?.toString().orEmpty().ifEmpty {
        textView.hint?.toString().orEmpty()
    }

/** [compoundDrawables] centers the icon on the view's cross-axis, pinned to its own edge on the main axis. */
private fun centerOffset(containerDp: Long, contentDp: Long): Long = (containerDp - contentDp) / 2

/** The size [TextView] draws a compound drawable at: its assigned bounds, not its intrinsic size. */
private val Drawable.boundsLeftPx: Int get() = bounds.left
private val Drawable.boundsTopPx: Int get() = bounds.top
private val Drawable.boundsWidthPx: Int get() = bounds.right - bounds.left
private val Drawable.boundsHeightPx: Int get() = bounds.bottom - bounds.top

private const val TEXT_PIXELS_LAYER_ID = "text-pixels"
private const val MEDIUM_SANS_SERIF_FAMILY = "sans-serif-medium"

// Matches the Compose decomposer's limit for keeping letter-spaced text structured.
private const val MAX_STRUCTURED_LETTER_SPACING_SP = 0.5f

/** [android.widget.TextView.getCompoundDrawables] is always ordered [left, top, right, bottom]. */
private const val LEFT_DRAWABLE_INDEX = 0
private const val TOP_DRAWABLE_INDEX = 1
private const val RIGHT_DRAWABLE_INDEX = 2
private const val BOTTOM_DRAWABLE_INDEX = 3

/**
 * Isolates the actual background-drawable-only draw so it can be substituted in tests. Draws only
 * [View.getBackground], never the full view - the view's own content (text, in
 * [CapturedTextViewMapper]'s case) is already captured separately, and baking it into this bitmap
 * too would render it twice.
 */
internal fun interface ViewBackgroundRasterizer {
    fun rasterize(view: View): Bitmap?
}

internal class DefaultViewBackgroundRasterizer(
    private val internalLogger: InternalLogger = InternalLogger.UNBOUND,
    private val softwareDrawables: SoftwareDrawableResolver = SoftwareDrawableResolver()
) : ViewBackgroundRasterizer {

    @Suppress("TooGenericExceptionCaught")
    override fun rasterize(view: View): Bitmap? {
        val background = view.background ?: return null
        var bitmap: Bitmap? = null
        return try {
            softwareDrawables.resolve(background)?.let { drawable ->
                // A very tall or wide view is drawn smaller rather than allocated at full resolution.
                val (width, height) = PixelCaptureEligibility.rasterSize(view.width, view.height)
                val captured = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                bitmap = captured
                val canvas = Canvas(captured)
                canvas.scale(width / view.width.toFloat(), height / view.height.toFloat())
                val originalBounds = drawable.copyBounds()
                drawable.setBounds(0, 0, view.width, view.height)
                try {
                    drawable.draw(canvas)
                } finally {
                    // The drawable may be the live one the real View still uses for its own rendering -
                    // its bounds must be restored, not left at whatever this capture needed.
                    drawable.bounds = originalBounds
                }
                captured
            }
        } catch (e: Exception) {
            bitmap?.recycle()
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.MAINTAINER,
                { "Failed to rasterize view background for pixel-fallback capture" },
                e,
                onlyOnce = true
            )
            null
        }
    }
}

/**
 * Isolates a compound drawable's own draw so it can be substituted in tests. Draws only [drawable]
 * within its assigned bounds, never the owning [TextView] - its text is already captured separately.
 */
internal fun interface CompoundDrawableRasterizer {
    fun rasterize(drawable: Drawable, widthPx: Int, heightPx: Int): Bitmap?
}

internal class DefaultCompoundDrawableRasterizer(
    private val internalLogger: InternalLogger = InternalLogger.UNBOUND,
    private val softwareDrawables: SoftwareDrawableResolver = SoftwareDrawableResolver()
) : CompoundDrawableRasterizer {

    @Suppress("TooGenericExceptionCaught")
    override fun rasterize(drawable: Drawable, widthPx: Int, heightPx: Int): Bitmap? {
        var bitmap: Bitmap? = null
        return try {
            softwareDrawables.resolve(drawable)?.let { softwareDrawable ->
                // An icon larger than the raster budget is drawn smaller rather than allocated at full resolution.
                val (width, height) = PixelCaptureEligibility.rasterSize(widthPx, heightPx)
                val captured = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                bitmap = captured
                val canvas = Canvas(captured)
                canvas.scale(width / widthPx.toFloat(), height / heightPx.toFloat())
                // The drawable may be the live instance the real View still uses for its own rendering, so
                // its bounds stay untouched: the canvas moves to where the view draws it instead.
                canvas.translate(-softwareDrawable.bounds.left.toFloat(), -softwareDrawable.bounds.top.toFloat())
                softwareDrawable.draw(canvas)
                captured
            }
        } catch (e: Exception) {
            bitmap?.recycle()
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.MAINTAINER,
                { "Failed to rasterize compound drawable for pixel-fallback capture" },
                e,
                onlyOnce = true
            )
            null
        }
    }
}
