/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.GenericFontFamily
import androidx.compose.ui.text.style.TextAlign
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
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.compose.internal.mappers.semantics.TextLayoutInfo
import com.datadog.android.sessionreplay.compose.internal.utils.transformCapturedText
import com.datadog.android.sessionreplay.model.MobileSegment

/** Applies the effective text policy before text enters a captured snapshot. */
internal class GranularComposeTextMapper(
    private val screenDensity: Float,
    private val convertColor: (Long) -> String?
) {
    // One mapper serves one capture, so adjacent text with the same style shares one immutable value.
    private var lastTextStyle: CapturedTextStyle? = null
    private var lastTextColor: ULong = 0uL
    private var lastFallbackColor: String? = null

    /** [fallbackColor] is the nearest resolved background, used when the text carries no color. */
    fun map(
        identity: CapturedIdentity,
        bounds: CapturedBounds,
        layout: TextLayoutInfo,
        privacy: TextAndInputPrivacy,
        input: Input,
        fallbackColor: String?
    ): CapturedWireframe.Text = CapturedWireframe.Text(
        identity = identity,
        bounds = bounds,
        text = if (input.isPassword) PASSWORD_MASK else transformCapturedText(layout.text, privacy, input.isInput),
        textStyle = textStyleOf(layout, fallbackColor),
        textPosition = if (input.isEditable) {
            CapturedTextPosition(
                CapturedPadding(
                    left = if (input.isInnerTextLayout) 0L else (EDIT_TEXT_START_PADDING * screenDensity).toLong()
                ),
                CapturedAlignment(CapturedHorizontalAlignment.LEFT, CapturedVerticalAlignment.CENTER)
            )
        } else {
            CapturedTextPosition(
                alignment = CapturedAlignment(
                    horizontal = when (layout.textAlign) {
                        TextAlign.End, TextAlign.Right -> CapturedHorizontalAlignment.RIGHT
                        TextAlign.Center, TextAlign.Justify -> CapturedHorizontalAlignment.CENTER
                        else -> CapturedHorizontalAlignment.LEFT
                    }
                )
            )
        }
    )

    private fun textStyleOf(layout: TextLayoutInfo, fallbackColor: String?): CapturedTextStyle {
        val fontFamily = layout.fontFamily
        val family = if (fontFamily is GenericFontFamily && fontFamily != FontFamily.SansSerif) {
            fontFamily.name
        } else {
            DEFAULT_FONT_FAMILY
        }
        val truncationMode = when (layout.textOverflow) {
            MobileSegment.TruncationMode.CLIP -> CapturedTruncationMode.CLIP
            MobileSegment.TruncationMode.HEAD -> CapturedTruncationMode.HEAD
            MobileSegment.TruncationMode.TAIL -> CapturedTruncationMode.TAIL
            MobileSegment.TruncationMode.MIDDLE -> CapturedTruncationMode.MIDDLE
            null -> null
        }
        lastTextStyle?.takeIf {
            lastTextColor == layout.color && lastFallbackColor == fallbackColor &&
                it.matches(family, layout.fontSize, truncationMode)
        }?.let { return it }
        return CapturedTextStyle(
            family = family,
            size = layout.fontSize,
            color = convertColor(layout.color.toLong()) ?: fallbackColor ?: DEFAULT_TEXT_COLOR,
            truncationMode = truncationMode
        ).also {
            lastTextStyle = it
            lastTextColor = layout.color
            lastFallbackColor = fallbackColor
        }
    }

    private fun CapturedTextStyle.matches(family: String, size: Long, truncationMode: CapturedTruncationMode?) =
        this.family == family && this.size == size && this.truncationMode == truncationMode

    /**
     * How a text node's input semantics affect its captured value and position. [isInnerTextLayout]
     * text is already positioned at an editable's measured inner layout, so it adds no start padding.
     */
    data class Input(
        val isInput: Boolean,
        val isEditable: Boolean,
        val isPassword: Boolean,
        val isInnerTextLayout: Boolean
    )

    private companion object {
        const val DEFAULT_FONT_FAMILY = "roboto, sans-serif"
        const val DEFAULT_TEXT_COLOR = "#000000FF"
        const val PASSWORD_MASK = "***"
        const val EDIT_TEXT_START_PADDING = 4L
    }
}
